// party_swap.cpp - changing a party member in the middle of a battle (GitHub #177).
//
// The member whose command menu is open goes to the bench and one from the PHS takes the place. A
// hotkey, the BOOST row or the second screen (companion.cpp's command 9) opens the list: the battle
// is paused (0xDC0E70, what Start sets) while the player picks, with the D-pad, OK and Cancel here
// (ff7_swap_pad) or by touch (commands 10 and 20 + id); SwapPicker.java and DsView.java draw it. Off unless
// Settings > Game rules > "Swap members in battle" is on (boosters.txt partyswap=on). When the
// battle is over the party is again what it was before it: field scripts count on it.
//
// The game has every piece of this (1.02 US), so the game's own code does the work:
//   0x43478F(slot, 0)   the event a knocked-out member gets: closes the menu, empties the gauge
//   0x6C545B, 0x5CB2CC  (slot) the 0x440-byte record: equipment, stats, commands, spells
//   0x5CF650            the battle's own data for all three slots; it passes over an empty slot
//                       (party id 0xFF), so with the other two hidden it sets up just one
//   0x703517            the Limits in the records, passing over an empty slot too
//   0x4339C2(slot)      how fast the gauge fills
//   0x42CA34(from, to)  the model's state
//   0x42A330(0, 0, slot, "NAME.DAT")  frees the slot's model and loads another; Vincent's Limits
//                       do this in battle (animation script code at 0x42402A), followed by the
//                       same relocation of the file's offsets and 0x42B66A(slot) as here
#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include "common.h"
#include "globals.h"
#include "ff7.h"
#include "log.h"
#include "gamehacks.h"
#include "ff7_savestate.h"
#include "ff7_text_utf8.h"

extern "C" int ff7_party_swap_on = 0;

namespace {

template <class T> T rd(uint32_t a) { T v; std::memcpy(&v, (const void *)(uintptr_t)a, sizeof v); return v; }
template <class T> void wr(uint32_t a, T v) { std::memcpy((void *)(uintptr_t)a, &v, sizeof v); }
template <class R, class... A> R call(uint32_t va, A... a) { const gfn<R(A...)> f(va); return f(a...); }

constexpr uint32_t k_party = 0xDC0230;                          // three ids, 0xFF empty
// The game's own copy of the party from the start of the battle (0x41B5AB), put back as the battle
// ends (0x41B938). The results screen then writes HP and levels by place in the party: with the old
// members back in it they got the new ones' HP. So the copy is changed too, and the party before
// the battle comes back after the results, here.
constexpr uint32_t k_party_kept = 0x9AD1B0;
constexpr uint32_t k_actor = 0x9AB0DC, k_actor_n = 0x68;        // battle_actor_vars
constexpr uint32_t k_timer = 0x9A8B10, k_timer_n = 0x44;        // gauge and its speed, status timers
constexpr uint32_t k_extra = 0x9A8DB8, k_extra_n = 0x34;        // Limit gauge, kills, who is manipulated
constexpr uint32_t k_model = 0xBE1178, k_model_n = 0x1AEC;      // battle_model_state
constexpr uint32_t k_small = 0xBF23C0, k_small_n = 0x74;        // battle_model_state_small
constexpr uint32_t k_shown = 0x9A87F4;                          // 16 bytes: id, idle script, ..., status
constexpr uint32_t k_models = 0xBFB2B8, k_names = 0x7C27B8;     // loaded models by slot; file names
constexpr uint32_t k_events = 0x9AAD70, k_event_at = 0xBF2A38;  // animations waiting (12 bytes each)

struct Kept {
    uint32_t magic;
    uint8_t before[3], now[3];   // the party before the battle, and as changed
    uint8_t changed, names_ok;
    uint8_t names[9][3];         // the names' first letters, see repair_names
} g{};
constexpr uint32_t k_magic = 0x50415753;

int g_wait;                      // a change asked for, waiting for an animation to end (frames)
// Why not: on the game's screen, and "swapno" for the second screen's message box, which counts them.
int g_no;
std::string g_no_why;
void say_no(const char *why) {
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Swap member: %s", why);
    g_no++;
    g_no_why = why;
    g_no_why[0] = (char)std::toupper((unsigned char)g_no_why[0]);
}

int g_want = -1;                 // who comes in then; -1: open the list
constexpr uint32_t k_paused = 0xDC0E70;                         // Start's pause: nothing in the battle moves

// The list, while the player picks. The game thread owns it; the commands from the screens arrive there too.
struct Pick { bool open; int sel, n; uint8_t id[8]; bool ok[8]; } g_pick{};
std::atomic<bool> g_swallow{ false };                           // the presses that closed it stay unseen until let go

savemap_char *member(unsigned id) {
    savemap *sm = ff7_externals.savemap;
    return sm && id < 9 ? &sm->chars[id] : nullptr;
}
uint8_t *bytes(savemap_char *c) { return reinterpret_cast<uint8_t *>(c); }

int driver_mode() { struct game_mode *m = getmode_cached(); return m ? (int)m->driver_mode : -1; }

// Someone the PHS would offer: joined, not away, not held in the party, really that character
// (young Cloud and Sephiroth use Cait Sith's and Vincent's places), standing.
bool on_bench(unsigned id) {
    savemap *sm = ff7_externals.savemap;
    if (id >= 9 || !(sm->phs_visi >> id & 1) || (sm->phs_lock >> id & 1)) return false;
    for (int i = 0; i < 3; i++) if (rd<uint8_t>(k_party + i) == id) return false;
    const uint8_t *c = bytes(member(id));
    return c[0] == id && rd<uint16_t>((uint32_t)(uintptr_t)(c + 0x2C)) > 0;
}

bool listed(unsigned id) {                                      // on_bench, or knocked out: shown, not to be picked
    savemap *sm = ff7_externals.savemap;
    if (id >= 9 || !(sm->phs_visi >> id & 1) || (sm->phs_lock >> id & 1) || bytes(member(id))[0] != id) return false;
    for (int i = 0; i < 3; i++) if (rd<uint8_t>(k_party + i) == id) return false;
    return true;
}

void pick_close() {
    if (!g_pick.open) return;
    g_pick.open = false;
    g_swallow = true;
    wr<uint8_t>(k_paused, 0);
}

void pick_open() {
    g_pick = {};
    for (unsigned id = 0; id < 9 && g_pick.n < 6; id++) if (listed(id)) { g_pick.ok[g_pick.n] = on_bench(id); g_pick.id[g_pick.n++] = (uint8_t)id; }
    while (g_pick.sel < g_pick.n && !g_pick.ok[g_pick.sel]) g_pick.sel++;
    if (g_pick.sel >= g_pick.n) return;
    g_pick.open = true;
    wr<uint8_t>(k_paused, 1);
}

int next_member(unsigned after) {
    for (unsigned k = 1; k < 9; k++) if (on_bench((after + k) % 9)) return (int)((after + k) % 9);
    return -1;
}

// 0 now, 1 in a moment, 2 not here (why).
int can_change(const char **why) {
    *why = "";
    if (driver_mode() != MODE_BATTLE || !ff7_externals.savemap) { *why = "only in battle"; return 2; }
    savemap *sm = ff7_externals.savemap;
    if (rd<uint16_t>(0x9AB0CC) & 8) { *why = "not in the Battle Square"; return 2; }
    if (rd<uint16_t>(0x9AB0C8) >= 0x3D0) { *why = "not in the final battles"; return 2; }
    // a place left empty although others could fill it: the story picked this party
    int empty = 0;
    for (int i = 0; i < 3; i++) empty += rd<uint8_t>(k_party + i) == 0xFF;
    if (empty) { *why = "not with this party"; return 2; }
    const unsigned slot = rd<uint8_t>(0xDC3C7C);
    if (rd<int16_t>(0x91EF9C) != 1 || slot > 2) { *why = "open a member's commands first"; return 2; }
    const unsigned id = rd<uint8_t>(k_party + slot);
    if (id >= 9 || bytes(member(id))[0] != id || (sm->phs_lock >> id & 1)) { *why = "this member has to stay"; return 2; }
    const uint32_t status = rd<uint32_t>(k_actor + k_actor_n * slot);
    if (status & 1u) { *why = "this member is knocked out"; return 2; }
    if (status & 0x00001800u) { *why = "not while a Frog or Mini"; return 2; }
    if (rd<uint8_t>(k_extra + k_extra_n * slot + 6)) { *why = "not while manipulating"; return 2; }
    if (rd<uint8_t>(k_timer + k_timer_n * slot + 0x29) & 8) { *why = "not after a transformation"; return 2; }
    if (next_member(id) < 0) { *why = "nobody else is available"; return 2; }
    if (rd<uint16_t>(0x9AB0C2)) { *why = "the battle is over"; return 2; }
    const int8_t at = rd<int8_t>(k_event_at);
    if (rd<uint8_t>(0xBFCDFC) != 4 || at < 0 || at >= 64 || rd<int8_t>(k_events + 12 * (uint32_t)at) != -1) return 1;
    return 0;
}

// The slot's model file: Barret's and Vincent's go by the weapon, as when a battle starts (0x5BE20B).
uint32_t model_file(unsigned id, unsigned slot) {
    const unsigned w = rd<uint8_t>(0xDBA498 + 0x440 * slot + 0x411) >> 4;
    unsigned m = id;
    if (id == 1 && w >= 1 && w <= 3) m = 10 + w;
    else if (id == 7 && w >= 1 && w <= 2) m = 13 + w;
    else if (id == 0 && rd<uint16_t>(0x9A8750) == 0x4E) m = 16;
    return rd<uint32_t>(k_names + 4 * m);
}

void leave(unsigned slot, unsigned id) {
    const uint32_t a = k_actor + k_actor_n * slot, x = k_extra + k_extra_n * slot;
    uint8_t *c = bytes(member(id));
    const uint32_t cva = (uint32_t)(uintptr_t)c;
    // what the end of a battle writes back for a member (0x5C6B60, 0x431890, 0x4317A1)
    const uint32_t hp = rd<uint32_t>(a + 0x2C);
    wr<uint16_t>(cva + 0x2C, (uint16_t)(hp > 9999 ? 9999 : hp));
    wr<uint16_t>(cva + 0x30, rd<uint16_t>(a + 0x28));
    c[0x0F] = rd<uint8_t>(x + 8);
    c[0x1F] = (uint8_t)(rd<uint32_t>(a) & 0x30);
    call<int>(0x5C7090, cva, (uint32_t)rd<uint8_t>(x + 7), (uint32_t)rd<uint8_t>(x + 4));   // kills, Limits used
    const uint32_t learned = rd<uint32_t>(x + 0x24) ^ rd<uint32_t>(x + 0x28);
    if (learned) call<void>(0x5C6DB5, cva, learned);                                        // Enemy Skills
    if (g.names_ok) std::memcpy(c + 0x10, g.names[id], 3);
}

void change(unsigned slot, unsigned id) {
    const unsigned old = rd<uint8_t>(k_party + slot);
    const uint32_t a = k_actor + k_actor_n * slot, t = k_timer + k_timer_n * slot, m = k_model + k_model_n * slot,
                   s = k_small + k_small_n * slot, sh = k_shown + 16 * slot;
    if (!g.changed) {
        g.magic = k_magic;
        for (int i = 0; i < 3; i++) g.before[i] = g.now[i] = rd<uint8_t>(k_party + i);
        g.changed = 1;
    }
    const uint32_t was = rd<uint32_t>(a + 4);
    leave(slot, old);

    // the old member's turn, waiting actions and timers (as 0x434E47, the game's "leave the battle")
    call<void>(0x43478F, slot, 0u);
    call<void>(0x433112, slot);
    for (uint32_t i = 0; i < 0x40; i++) if (rd<int8_t>(0x9A988E + 8 * i) == (int8_t)slot) wr<uint8_t>(0x9A988E + 8 * i, 0xFF);
    wr<uint8_t>(0x9A9A8C + 8 * slot, 0xFF);
    std::memset((void *)(uintptr_t)(t + 0x10), 0, 0x18);

    // the new member's record and battle data
    uint8_t party[3], shown[3];
    for (int i = 0; i < 3; i++) { party[i] = rd<uint8_t>(k_party + i); shown[i] = rd<uint8_t>(k_shown + 16 * i); }
    party[slot] = shown[slot] = (uint8_t)id;
    wr<uint8_t>(k_party + slot, (uint8_t)id);
    wr<uint8_t>(k_party_kept + slot, (uint8_t)id);
    call<void>(0x6C545B, slot);
    call<void>(0x5CB2CC, slot);
    const uint16_t members = rd<uint16_t>(0x9AB0B8);
    for (unsigned i = 0; i < 3; i++) if (i != slot) wr<uint8_t>(k_party + i, 0xFF);
    call<void>(0x703517);                                        // the Limits of the level
    call<void>(0x5CF650);
    for (int i = 0; i < 3; i++) { wr<uint8_t>(k_party + i, party[i]); wr<uint8_t>(k_shown + 16 * i, shown[i]); }
    wr<uint16_t>(0x9AB0B8, members);
    call<void>(0x5CB127);                                        // Gil Plus, Enemy Lure: the party's sum
    call<void>(0x4339C2, slot);

    // side and back attacks (0x5D0CA0) stay as they are for this place
    uint32_t flags = (rd<uint32_t>(a + 4) & ~0x82u) | (was & 0x82u);
    const uint16_t kind = rd<uint16_t>(0x9AAD20);
    if (kind == 2) flags ^= 0x40;
    else if (kind > 2) flags &= ~0x40u;
    wr<uint32_t>(a + 4, flags);
    const bool back = flags & 0x40, was_back = was & 0x40;
    wr<uint16_t>(sh + 6, back ? 1 : 0);
    if (back != was_back) {
        const uint8_t layout = rd<uint8_t>(0xBFD0E0);
        int step = rd<int16_t>(0x7C2458 + 6u * layout + 2 * slot) == 0 ? 0x204 : -0x204;
        if (!back) step = -step;
        const uint32_t z = 0xBFD0A4 + 6 * slot;
        wr<int16_t>(z, (int16_t)(rd<int16_t>(z) + step));
        wr<int16_t>(m + 0x16A, (int16_t)(rd<int16_t>(m + 0x16A) + step));
    }

    const uint32_t status = rd<uint32_t>(a);
    wr<uint32_t>(sh + 8, status & 0x0FFFFFFFu);
    wr<uint32_t>(sh + 12, status & 0x0FFFFFFFu);
    wr<uint16_t>(t + 0x3C, rd<uint16_t>(a + 0x2C));              // the numbers drawn
    wr<uint16_t>(t + 0x3E, rd<uint16_t>(a + 0x28));
    wr<uint8_t>(t + 0x0E, rd<uint8_t>(t + 0x0E) | 0xF);
    wr<uint16_t>(t + 4, 0xE000);                                 // the turn comes back almost at once

    // the model
    const uint8_t idle = rd<uint8_t>(a + 0x10), held = rd<uint8_t>(m + 0x25);
    call<void>(0x42CA34, slot, slot + 1);
    wr<uint8_t>(m + 0x25, (uint8_t)(held & ~2));
    wr<uint8_t>(s + 0x32, (uint8_t)slot);
    wr<uint16_t>(s + 0x0C, 0);
    wr<uint32_t>(s, status & 0x0FFFFFFFu);
    wr<uint32_t>(0xBFB2A8 + 4 * slot, status & 0x0FFFFFFFu);
    wr<uint8_t>(m + 0x3C, 0);                                    // the script from its start
    call<uint32_t>(0x42A330, 0u, 0u, slot, model_file(id, slot));
    const uint32_t model = rd<uint32_t>(k_models + 4 * slot);
    if (model) {
        wr<uint32_t>(m + 0xBA8, model);
        wr<uint16_t>(m + 0x0E, 0);
        for (uint32_t o : { 0xB9Cu, 0xBA0u, 0xBA4u, 0x1AC4u }) wr<uint32_t>(m + o, 0);
        call<void>(0x42C21B, slot);                              // the weapon's place in the hand
        const uint32_t base = rd<uint32_t>(model);
        for (uint32_t i = 0; i < 0x4A; i++) wr<uint32_t>(base + 0x68 + 4 * i, rd<uint32_t>(base + 0x68 + 4 * i) + base);
        for (uint32_t i = 0; i < 8; i++) wr<uint32_t>(base + 0x24 + 4 * i, rd<uint32_t>(base + 0x24 + 4 * i) + base);
        call<void>(0x42B66A, slot);
        wr<uint16_t>(m + 2, idle);
        wr<uint8_t>(sh + 1, idle);
        wr<uint8_t>(0xBF2DF8 + slot, idle);
        wr<uint8_t>(m + 0x3E, rd<uint8_t>(m + 0x3E) | 5);
    } else ffnx_error("[swap] no model for member %u in slot %u\n", id, slot);
    call<void>(0x5C86E0, slot, 0u, 0u);                          // the character's start-of-battle script
    g.now[slot] = (uint8_t)id;
    std::fprintf(stderr, "[swap] slot %u: member %u -> %u, HP %u/%u, status %08X, flags %08X (was %08X), model %08X\n", slot, old, id,
                 rd<uint32_t>(a + 0x2C), rd<uint32_t>(a + 0x30), status, flags, was, model);
}

// Enhanced Stock UI's mini avatars write a picture over the start of the party's names (character
// +0x0F to +0x12) for the battle and put back the saved bytes at the end, by place in the party:
// after a change they would go to the wrong member. The letters from before the battle are kept
// and written back; +0x0F is the Limit gauge, which the battle still has.
void repair_names() {
    if (!g.names_ok) return;
    for (unsigned id = 0; id < 9; id++) std::memcpy(bytes(member(id)) + 0x10, g.names[id], 3);
    for (unsigned i = 0; i < 3; i++) if (g.now[i] < 9) bytes(member(g.now[i]))[0x0F] = rd<uint8_t>(k_extra + k_extra_n * i + 8);
}

int ss_save(void *, ff7_ss_writer put, void *buf) { return put(buf, &g, sizeof g); }
void ss_restore(void *, const void *data, size_t n) {
    g = {};
    g_wait = 0;
    if (n != sizeof g) return;
    std::memcpy(&g, data, n);
    if (g.changed && g.magic != k_magic) g = {};
}
void ss_before(void *) { g = {}; g_wait = 0; g_pick.open = false; }                  // a state without the record: nothing changed
const ff7_savestate_hook g_hook = { "party-swap", nullptr, ss_save, ss_before, ss_restore, nullptr };
struct Register { Register() { ff7_savestate_register(&g_hook); } } g_register;

}  // namespace

extern "C" void ff7_party_swap_request() {
    if (g_pick.open) { pick_close(); return; }                   // the same button again: never mind
    g_want = -1;
    if (!ff7_party_swap_on) { show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Swap members in battle is off (Settings, Game rules)"); return; }
    const char *why;
    if (can_change(&why) == 2) { say_no(why); return; }
    g_wait = 600;
}

extern "C" void ff7_party_swap_cancel() { pick_close(); }
extern "C" void ff7_party_swap_choose(int id) {
    if (!g_pick.open || id < 0 || !on_bench((unsigned)id)) return;
    pick_close();
    g_want = id;
    g_wait = 600;
}

// The pad while the list is open (src/android's pad read): it moves here, the game sees nothing. Two columns.
extern "C" int ff7_swap_pad(unsigned short buttons, short lx, short ly, unsigned short ok, unsigned short cancel) {
    static unsigned short before;
    static std::chrono::steady_clock::time_point repeat;
    constexpr int k_tilt = 16000;
    if (lx < -k_tilt) buttons |= 4; else if (lx > k_tilt) buttons |= 8;
    if (ly > k_tilt) buttons |= 1; else if (ly < -k_tilt) buttons |= 2;
    if (!g_pick.open) {
        before = buttons;
        if (g_swallow && !buttons) g_swallow = false;
        return g_swallow;
    }
    const auto now = std::chrono::steady_clock::now();
    unsigned short fresh = buttons & (unsigned short)~before;
    if (fresh & 15) repeat = now + std::chrono::milliseconds(400);
    else if ((buttons & 15) && now >= repeat) { fresh |= buttons & 15; repeat = now + std::chrono::milliseconds(130); }
    before = buttons;
    int to = g_pick.sel;
    const int step = fresh & 1 ? -2 : fresh & 2 ? 2 : fresh & 4 ? -1 : fresh & 8 ? 1 : 0;
    // the next one that can be picked that way; left and right stay in their row
    for (int k = to + step; step && k >= 0 && k < g_pick.n; k += step) {
        if ((step == 1 || step == -1) && k / 2 != g_pick.sel / 2) break;
        if (g_pick.ok[k]) { to = k; break; }
    }
    g_pick.sel = to;
    if (fresh & cancel) pick_close();
    else if (fresh & ok) ff7_party_swap_choose(g_pick.id[g_pick.sel]);
    return 1;
}

extern "C" int ff7_party_swap_picking() { return g_pick.open; }

// ,"pick":{...} for the screens while it is open (companion.cpp's snapshot).
std::string ff7_party_swap_json() {
    if (!g_pick.open) return g_no ? "\"swapno\":" + std::to_string(g_no) + ",\"swapwhy\":\"" + g_no_why + "\"," : "";
    char b[256];
    const unsigned who = rd<uint8_t>(k_party + std::min<unsigned>(2, rd<uint8_t>(0xDC3C7C)));
    savemap_char *w = member(who);
    auto name = [&](unsigned id, savemap_char *c) {              // ESUI's mini avatars write over the party's first letters
        char n[12];
        std::memcpy(n, c->name, sizeof n);
        if (g.names_ok) std::memcpy(n, g.names[id], 3);
        return ff7text::to_utf8(n, sizeof n);
    };
    std::string j = "\"pick\":{\"who\":\"" + (w ? name(who, w) : std::string()) + "\",\"sel\":" + std::to_string(g_pick.sel) + ",\"list\":[";
    for (int i = 0; i < g_pick.n; i++) {
        savemap_char *c = member(g_pick.id[i]);
        const unsigned hp = c->hp, mp = c->mp;
        std::snprintf(b, sizeof b, "%s{\"id\":%u,\"name\":\"%s\",\"lv\":%u,\"hp\":%u,\"mhp\":%u,\"mp\":%u,\"mmp\":%u,\"ok\":%d}", i ? "," : "",
                      g_pick.id[i], name(g_pick.id[i], c).c_str(), (unsigned)(uint8_t)c->level, hp, std::max<unsigned>(hp, c->max_hp),
                      mp, std::max<unsigned>(mp, c->max_mp), g_pick.ok[i] ? 1 : 0);
        j += b;
    }
    return j + "]},";
}

// Once per frame on the game thread (boosters.cpp).
extern "C" void ff7_party_swap_frame() {
    if (!ff7_externals.savemap) return;
    const int mode = driver_mode();
    if (g_pick.open) {
        const char *w;
        if (mode != MODE_BATTLE || can_change(&w) == 2) pick_close();   // a state loaded, the game left
        else { wr<uint8_t>(k_paused, 1); return; }
    }
    if (mode == MODE_FIELD || mode == MODE_WORLDMAP) {
        if (g.changed) {
            repair_names();
            // only a party that is still ours: a script may have picked another already
            bool ours = true;
            for (int i = 0; i < 3; i++) ours &= rd<uint8_t>(k_party + i) == g.now[i];
            if (ours) {
                for (int i = 0; i < 3; i++) wr<uint8_t>(k_party + i, g.before[i]);
                // their records, as the game does after the PHS (0x61F739); it fills in the Limits
                // when the mode changes, which was just before this
                for (unsigned i = 0; i < 3; i++) if (g.before[i] != 0xFF) { call<void>(0x6C545B, i); call<void>(0x5CB2CC, i); }
                call<void>(0x5CB127);
                call<void>(0x703517);
            }
            std::fprintf(stderr, "[swap] battle over: party %s (%u %u %u)\n", ours ? "as before it" : "changed by the game, left alone",
                         rd<uint8_t>(k_party), rd<uint8_t>(k_party + 1), rd<uint8_t>(k_party + 2));
            std::fprintf(stderr, "[swap] HP / Limit now:");
            for (unsigned id = 0; id < 9; id++) std::fprintf(stderr, " %u/%u", (unsigned)(uint16_t)member(id)->hp, bytes(member(id))[0x0F]);
            std::fprintf(stderr, "\n");
            g = {};
        }
        for (unsigned id = 0; id < 9; id++) std::memcpy(g.names[id], bytes(member(id)) + 0x10, 3);
        g.names_ok = 1;
        g_wait = 0;
        return;
    }
    if (mode == MODE_MAIN_MENU || mode == MODE_GAMEOVER) { g = {}; g_wait = 0; return; }
    if (g_wait <= 0) return;
    g_wait--;
    const char *why;
    const int r = can_change(&why);
    // the list opens at once, even in the middle of a blow (Start's pause needs phase 4); the change waits for its end
    if (g_want < 0 && r != 2 && rd<uint8_t>(0xBFCDFC) == 4) { g_wait = 0; pick_open(); return; }
    if (r == 1) return;
    g_wait = 0;
    if (r == 2) {                                                // the turn went on meanwhile
        if (g_want >= 0) say_no(why);
        return;
    }
    if (on_bench((unsigned)g_want)) change(rd<uint8_t>(0xDC3C7C), (unsigned)g_want);
}
