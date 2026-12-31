// battle_menu.cpp - the touch battle menu on the bottom screen (CompanionView "bm").
//
// The game's battle menu, read from its own memory (1.02 US), so mods that change commands,
// spells, items or Limits show what they changed; the bottom screen draws it its own way.
// A tap is never a command of its own: the game thread presses the D-pad toward what was
// tapped, one step at a time, measuring the game's cursor after every step, then presses OK.
// The real pad keeps working throughout (the presses are added to it), and the bottom screen
// highlights wherever the game's cursor is, whoever moved it.
//
// The menu (found in sub_006DB0EE, the battle menu's frame function, and its handlers):
//   0x91EF9C  s16  the open window: -1 none (nobody choosing), 0 choosing a target, 1 the
//                  command menu, 2 Change, 3 Defend, 4 E.Skill, 5 Item, 6 Magic, 7 Summon,
//                  0x18 Limit (others: the slot reels, W-commands' second pick, ...)
//   0xDC3C7C  u8   the party slot choosing
//   0xDBA498 + 0x440 * slot  the slot's battle record: +0x4C 16 commands of 6 bytes (id first,
//                  0xFF empty; column c row r at (c * 4 + r)), +0x21 columns; +0xAC the Limits
//                  (attack - 0x80, 0x7F ends); +0x108 56 spells, +0x2C8 16 summons, +0x348
//                  24 enemy skills, 8 bytes each (attack index first, 0xFF empty; MP cost +1)
//   0xDC20A0 + 0x700 * slot  the slot's cursors, 0x38 bytes each: +0 commands, +0x38 Item,
//                  +0x70 Magic, +0xA8 Summon, +0xE0 E.Skill, +0x118 Limit; in each +0 column,
//                  +4 row (on screen), +8 columns, +0xC rows shown, +0x14 first row shown
//   0x9AC354  320 battle items of 6 bytes: id (u16), count, target flags, restrictions
//                  (bit 1: not usable in battle), -
//   targets:  0xDC3C9C u8 the actor the hand is on (0-2 party, 4-9 enemies), 0xDC3C90 u8 the
//             targeting mode (4: the whole side, else one; 1 only the party, 2 only the enemies: Cure with
//             All reads 5, Braver 2, Attack 0), 0xDC3C60 u16
//             the actors that can be chosen, 0xDC3C84 u16 the action's target flags (8: L1 / R1
//             switch between one and all, 0x6E6B0E; 4: starts on all, 0x40: everyone)
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include "common.h"
#include "globals.h"
#include "ff7.h"
#include "log.h"
#include "ff7_text_utf8.h"

extern char *kernel2_sections[20];
extern uint32_t kernel2_section_counter;
extern "C" void ff7_platform_pad_inject(unsigned short buttons);   // src/android
extern "C" int ff7_booster_auto;
extern "C" int ff7_booster_escape;

namespace {

constexpr uint32_t k_state = 0x91EF9C, k_slot = 0xDC3C7C;
constexpr uint32_t k_rec = 0xDBA498, k_rec_stride = 0x440;
constexpr uint32_t k_cur = 0xDC20A0, k_cur_stride = 0x700;
constexpr uint32_t k_items = 0x9AC354;
constexpr uint32_t k_tgt_actor = 0xDC3C9C, k_tgt_mode = 0xDC3C90, k_tgt_mask = 0xDC3C60, k_tgt_flags = 0xDC3C84;
constexpr uint32_t k_tgt_index = 0xDC3C98;   // the targeting code's moving index, copied to k_tgt_actor
constexpr uint32_t k_tgt_start = 0xDC3C94;   // where the set-up starts it (copied to k_tgt_index)

template <class T> T rd(uint32_t a) { T v; std::memcpy(&v, (const void *)(uintptr_t)a, sizeof v); return v; }

// FF7 text to JSON-safe UTF-8 (accented letters kept, #111; control bytes dropped)
std::string ff7_text(const char *s, size_t n) { return ff7text::to_utf8(s, n); }

// kernel2 text: 8 command names, 9 attack names (spells, summons 0x38+, E.Skill 0x48+,
// Limits 0x80+), 10.. item, weapon, armor, accessory names
std::string ktext(int sec, unsigned i, int max = 40) {
    if ((uint32_t)sec >= kernel2_section_counter || !kernel2_sections[sec]) return "";
    const char *s = kernel2_sections[sec];
    const uint16_t *off = (const uint16_t *)s;
    if (i >= off[0] / 2u) return "";
    return ff7_text(s + off[i], max);
}

std::string item_name(unsigned id) {
    if (id < 128) return ktext(10, id);
    if (id < 256) return ktext(11, id - 128);
    if (id < 288) return ktext(12, id - 256);
    if (id < 320) return ktext(13, id - 288);
    return "";
}

// an attack's elements (kernel.bin section 2, 28 bytes each, element mask at +0x18), or 0
unsigned attack_elements(unsigned attack) {
    if (attack >= 128 || !ff7_externals.kernel_1to9_sections) return 0;
    const char *sec = ff7_externals.kernel_1to9_sections[1];
    if (!sec) return 0;
    return rd<uint16_t>((uint32_t)(uintptr_t)(sec + 28 * attack + 0x18));
}

void esc_append(std::string &j, const std::string &s) { j += '"'; j += s; j += '"'; }

struct Cursor { uint32_t col, row, cols, shown, top; };
Cursor cursor(int slot, uint32_t block) {
    const uint32_t b = k_cur + k_cur_stride * (uint32_t)slot + block;
    return { rd<uint32_t>(b), rd<uint32_t>(b + 4), rd<uint32_t>(b + 8), rd<uint32_t>(b + 0xC), rd<uint32_t>(b + 0x14) };
}

// the open list's cursor block and columns
bool list_block(int st, uint32_t *block) {
    switch (st) {
    case 4: *block = 0xE0; return true;    // E.Skill
    case 5: *block = 0x38; return true;    // Item
    case 6: *block = 0x70; return true;    // Magic
    case 7: *block = 0xA8; return true;    // Summon
    case 0x18: *block = 0x118; return true; // Limit
    default: return false;
    }
}

// The Limit window's record lists every Limit of the member's level, learned or not (Barret at the
// start: Big Shot and Mindblow). Learned is the savemap's: character +0x22, three bits a level.
// (The byte after the list, +0xB2, is not their number: 1 for a Tifa who knows two.)
bool limit_learned(int slot, int i) {
    savemap *sm = ff7_externals.savemap;
    if (!sm || slot < 0 || slot > 2) return true;
    const unsigned id = (unsigned char)sm->party_members[slot];
    if (id >= 9) return true;
    const uint8_t *c = (const uint8_t *)&sm->chars[id];
    const int level = c[0x0E], known = c[0x22] | c[0x23] << 8;
    if (level < 1 || level > 4 || !known) return true;
    return known >> (3 * (level - 1) + i) & 1;
}

// ---- steering ---------------------------------------------------------------------------
constexpr unsigned short PAD_UP = 0x0001, PAD_DOWN = 0x0002, PAD_LEFT = 0x0004, PAD_RIGHT = 0x0008;
constexpr unsigned short PAD_OK = 0x2000, PAD_CANCEL = 0x1000, PAD_R1 = 0x0200;
constexpr int k_hold = 4, k_gap = 7, k_max_steps = 90;   // 90 steps of 11 frames: ~16 s at most
// The game ignores presses while an attack plays, so the last press (OK or Cancel) is checked:
// if the window hasn't changed k_settle frames later it is pressed again, for about 4 seconds.
constexpr int k_settle = 20, k_final_tries = 12;

enum Goal { G_NONE, G_CMD, G_CHANGE, G_DEFEND, G_LIST, G_TARGET, G_BACK, G_ALL, G_OK };
struct Steer {
    Goal goal = G_NONE;
    int a = 0, b = 0;          // G_CMD: column, row; G_LIST: index; G_TARGET: actor
    int state = 0;             // the window the goal is in (G_LIST)
    int phase = 0, timer = 0, steps = 0;
    bool final_press = false;
    int slot0 = -1;            // whose turn the tap was for; another's turn ends it
    int fin_st = 0, fin_slot = 0, fin_tries = 0;
    int target_last = -1, target_prev = -1, target_loop = 0, same = 0, turns = 0, toggles = 0;
    int direct = 0;            // G_TARGET: how often the hand was put on the target outright (#173)
    unsigned short dir = 0;
    bool move_only = false;    // the D-pad's moves (ff7_bm_filter_pad): no OK at the goal
} g;

bool g_held;                   // a button of press() is down for the game
void press(unsigned short b, bool fin) {
    ff7_platform_pad_inject(b); g_held = true; g.phase = 1; g.timer = k_hold; g.final_press = fin;
    if (fin) { g.fin_st = rd<int16_t>(k_state); g.fin_slot = rd<uint8_t>(k_slot); }
}

// The list entries that exist, in the game's places (the bottom screen draws only these).
std::vector<int> shown_entries(int st, int slot) {
    std::vector<int> v;
    const uint32_t rec = k_rec + k_rec_stride * (uint32_t)slot;
    if (st == 5) {
        for (int i = 0; i < 320; i++) if (rd<uint16_t>(k_items + 6 * i) != 0xFFFF) v.push_back(i);
    } else if (st == 0x18) {
        for (int i = 0; i < 8; i++) {
            const uint8_t l = rd<uint8_t>(rec + 0xAC + i);
            if (l == 0x7F || l == 0xFF) break;
            if (limit_learned(slot, i)) v.push_back(i);
        }
    } else if (st == 4 || st == 6 || st == 7) {
        const uint32_t base = st == 6 ? 0x108 : st == 7 ? 0x2C8 : 0x348;
        const int n = st == 6 ? 56 : st == 7 ? 16 : 24;
        for (int i = 0; i < n; i++) if (rd<uint8_t>(rec + base + 8 * i) != 0xFF) v.push_back(i);
    }
    return v;
}

// ---- Auto battle (GitHub #161) -----------------------------------------------------------
// While it is on, whoever's command menu opens attacks by itself: the menu's first command (Attack, or
// what a materia put in its place: Slash-All, Flash, 4x-Cut...) on an enemy; with the Limit gauge full
// the game has Limit there, and the last learned one of the list is used. Everything goes through the
// steering above, so it is the game's own menu that is used. The player's own buttons and taps
// come first: it waits k_auto_wait_ms after the last one, and never touches a list the player opened.
constexpr long long k_auto_wait_ms = 3000;
constexpr int k_auto_delay = 6;                // frames between two of its moves: the windows open and close
std::atomic<long long> g_player_ms{ -1000000 };
int g_auto_own = -1;                           // the party slot whose command it chose, until the turn is over
bool g_auto_limit;                             // ... and that command was Limit
int g_auto_timer, g_auto_closed;

long long now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

// ---- Auto escape (GitHub #166) -----------------------------------------------------------
// While it is on, the party runs from every battle the game lets it run from: L1 and R1 are held for the
// player (src/android's pad asks escape_now() at each read). The conditions are the game's own (0x4326BF,
// which shows "Can't escape!" otherwise), so a boss or a pincer attack is fought as usual.
constexpr uint32_t k_battle_flags = 0x9A88A6;  // the formation's: 8 = no escape
constexpr uint32_t k_battle_layout = 0x9A88BC; // 2 and up (back attack, pincer...): no escape
constexpr uint32_t k_party_mask = 0x9AB0B8;   // the members in the battle, a bit each
constexpr uint32_t k_atb_speed = 0x9A8B12;    // ... and each one's, 0x44 apart: 0 when stopped or paralysed
constexpr uint32_t k_battle_end = 0x9AB0C2;    // not 0: the battle is over (4: escaped)

bool escape_now() {
    if (!ff7_booster_escape) return false;
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE || (rd<uint16_t>(k_battle_flags) & 8)
        || rd<uint16_t>(k_battle_layout) >= 2 || rd<uint16_t>(k_battle_end) != 0) return false;
    for (int i = 0; i < 3; i++)               // someone who can run
        if ((rd<uint16_t>(k_party_mask) >> i & 1) && rd<uint16_t>(k_atb_speed + 0x44 * i) != 0) return true;
    return false;
}

// Puts the hand on an actor as the game's own moves do (the targeting code, 0x6E6A2B / 0x6E6AF1): the
// moving index 0xDC3C98, then the hand's actor 0xDC3C9C. 0xDC3C94 too: the targeting's set-up (0x6E5DC0)
// copies it to both, and without it the hand was back on the old target the next frame (seen on the Thor).
void put_hand(int actor) {
    *(volatile uint8_t *)(uintptr_t)k_tgt_start = (uint8_t)actor;
    *(volatile uint8_t *)(uintptr_t)k_tgt_index = (uint8_t)actor;
    *(volatile uint8_t *)(uintptr_t)k_tgt_actor = (uint8_t)actor;
}

void auto_tick() {
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE) { g_auto_own = -1; return; }
    const int st = rd<int16_t>(k_state), slot = rd<uint8_t>(k_slot);
    // nobody choosing; not at once, a window may close for a few frames before the next opens (the reels)
    if (st < 0 || slot >= 3) { if (++g_auto_closed > 10) g_auto_own = -1; return; }
    g_auto_closed = 0;
    if (g.goal != G_NONE || escape_now()) return;   // running: no attacks meanwhile
    if (now_ms() - g_player_ms.load() < k_auto_wait_ms) { g_auto_timer = k_auto_delay; return; }
    if (--g_auto_timer > 0) return;
    g_auto_timer = k_auto_delay;
    Steer s;
    if (st >= 1 && st <= 3) {                  // the command menu (2, 3: the hand on Change, Defend)
        const uint32_t cmds = k_rec + k_rec_stride * (uint32_t)slot + 0x4C;
        int i = 0;
        while (i < 16 && rd<uint8_t>(cmds + 6 * i) == 0xFF) i++;
        if (i == 16) return;
        g_auto_own = slot;
        g_auto_limit = rd<uint8_t>(cmds + 6 * i) == 0x14;
        s.goal = G_CMD; s.a = i / 4; s.b = i % 4;
        g = s;
        return;
    }
    if (g_auto_own != slot || (st >= 4 && st <= 7)) { g_auto_own = -1; return; }   // the player's own choice
    if (st == 0x18) {
        const std::vector<int> v = shown_entries(st, slot);
        if (v.empty()) return;
        s.goal = G_LIST; s.a = v.back(); s.state = st;
    } else if (st == 0) {
        const int cur = rd<uint8_t>(k_tgt_actor);
        const uint16_t mask = rd<uint16_t>(k_tgt_mask);
        s.goal = G_TARGET; s.a = cur;
        // an attack never on the party's own side; a Limit where the game aims it (Healing Wind)
        if (!g_auto_limit && cur < 4)
            for (int a = 4; a < 10; a++) if (mask & (1u << a)) { s.a = a; break; }
        if (rd<uint8_t>(k_tgt_mode) & 4) s.goal = G_OK;                                  // all of them: just OK
    } else {                                   // Tifa's and Cait Sith's reels: OK stops each
        g_auto_timer = 20;
        s.goal = G_OK;
    }
    g = s;
}

}  // namespace

extern "C" { int ff7_booster_auto = 0, ff7_booster_escape = 0; }   // boosters.cpp switches them
extern "C" int ff7_bm_escape() { return escape_now() ? 1 : 0; }
// The player pressed something (src/android's pad, a tap on the bottom screen's battle menu).
extern "C" void ff7_bm_player_input() { g_player_ms.store(now_ms()); }

// From CompanionView (any thread): kind 1 command (a column, b row), 2 Change, 3 Defend,
// 4 list entry (a index, b the window it was tapped in), 5 target (a actor), 6 Back,
// 7 all targets at once (when the action can switch to all: R1, then OK).
extern "C" void ff7_bm_tap(int kind, int a, int b) {
    Steer s;
    s.goal = (Goal)kind; s.a = a; s.b = b; s.state = b;
    ff7_bm_player_input();
    g = s;
}

// The menu for the panels' snapshot (companion.cpp): "bm":{...}, or nothing outside a menu.
std::string ff7_bm_json() {
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE) return "";
    const int st = rd<int16_t>(k_state);
    const int slot = rd<uint8_t>(k_slot);
    std::string j = "\"bm\":{";
    char b[256];
    snprintf(b, sizeof b, "\"st\":%d,\"who\":%d", st, slot < 3 ? slot : -1);
    j += b;
    // the battle's Limit gauges as drawn (the record's +0x1B; the savemap's is the last battle's)
    // and the party's "Limit ready" bits (0x9A889E, set by 0x4375CE: 1 << slot)
    snprintf(b, sizeof b, ",\"lim\":[%u,%u,%u],\"ready\":%u", rd<uint8_t>(k_rec + 0x1B), rd<uint8_t>(k_rec + k_rec_stride + 0x1B),
             rd<uint8_t>(k_rec + 2 * k_rec_stride + 0x1B), rd<uint16_t>(0x9A889E) & 7u);
    j += b;
    if (st < 0 || slot >= 3) return j + "},";
    const uint32_t rec = k_rec + k_rec_stride * (uint32_t)slot;
    // the commands, column by column (4 rows each)
    const Cursor cc = cursor(slot, 0);
    snprintf(b, sizeof b, ",\"cc\":[%u,%u],\"cmds\":[", cc.col, cc.row);
    j += b;
    bool first = true;
    for (int i = 0; i < 16; i++) {
        const uint8_t id = rd<uint8_t>(rec + 0x4C + 6 * i);
        if (id == 0xFF) continue;
        snprintf(b, sizeof b, "%s{\"id\":%u,\"c\":%d,\"r\":%d,\"n\":", first ? "" : ",", id, i / 4, i % 4);
        j += b;
        esc_append(j, ktext(8, id));
        j += "}";
        first = false;
    }
    j += "]";
    // the most commands past the first column any party member has, so the bottom screen can
    // keep every character's buttons in the same places (Barret without Magic, Cloud with Steal)
    int xmax = 0;
    for (int s = 0; s < 3; s++) {
        const uint32_t r2 = k_rec + k_rec_stride * (uint32_t)s;
        int x = 0;
        for (int i = 4; i < 16; i++) if (rd<uint8_t>(r2 + 0x4C + 6 * i) != 0xFF) x++;
        xmax = std::max(xmax, std::min(x, 8));
    }
    snprintf(b, sizeof b, ",\"xmax\":%d", xmax);
    j += b;
    // the game's help line for what the cursor is on (kernel2 text 0 commands, 1 attacks, 2 items)
    std::string help;
    if (st == 1 && cc.col < 4 && cc.row < 4) {
        const uint8_t id = rd<uint8_t>(rec + 0x4C + 6 * (cc.col * 4 + cc.row));
        if (id != 0xFF) help = ktext(0, id, 90);
    } else if (st == 2) help = ktext(0, 0x12, 90);
    else if (st == 3) help = ktext(0, 0x13, 90);
    uint32_t block;
    if (list_block(st, &block)) {
        const Cursor lc = cursor(slot, block);
        snprintf(b, sizeof b, ",\"list\":{\"cols\":%u,\"col\":%u,\"row\":%u,\"top\":%u,\"shown\":%u,\"items\":[",
                 lc.cols ? lc.cols : 1, lc.col, lc.row, lc.top, lc.shown);
        j += b;
        const int mp = ff7_externals.battle_context ? ff7_externals.battle_context->actor_vars[slot].currentMP : 0;
        auto entry = [&](bool sep, const std::string &name, const char *cost, bool grey, unsigned elem) {
            snprintf(b, sizeof b, "%s{\"n\":", sep ? "," : "");
            j += b;
            esc_append(j, name);
            snprintf(b, sizeof b, ",\"c\":\"%s\",\"g\":%d,\"e\":%u}", cost, grey ? 1 : 0, elem);
            j += b;
        };
        if (st == 5) {                        // Item: the battle inventory, in order
            int last = -1;
            for (int i = 0; i < 320; i++) if (rd<uint16_t>(k_items + 6 * i) != 0xFFFF) last = i;
            for (int i = 0; i <= last; i++) {
                const uint32_t e = k_items + 6 * i;
                const uint16_t id = rd<uint16_t>(e);
                char cnt[16] = "";
                if (id != 0xFFFF) snprintf(cnt, sizeof cnt, "%u", (unsigned)rd<uint8_t>(e + 2));
                entry(i > 0, id == 0xFFFF ? "" : item_name(id), cnt, id == 0xFFFF || (rd<uint8_t>(e + 4) & 2), 0);
            }
        } else if (st == 0x18) {              // Limit
            for (int i = 0; i < 8; i++) {
                const uint8_t l = rd<uint8_t>(rec + 0xAC + i);
                if (l == 0x7F || l == 0xFF) break;
                if (limit_learned(slot, i)) entry(i > 0, ktext(9, 0x80u + l), "", false, 0);
                else entry(i > 0, "", "", true, 0);
            }
        } else {                              // Magic, Summon, E.Skill: fixed places
            const uint32_t base = st == 6 ? 0x108 : st == 7 ? 0x2C8 : 0x348;
            const int n = st == 6 ? 56 : st == 7 ? 16 : 24;
            const unsigned first_attack = st == 6 ? 0 : st == 7 ? 0x38 : 0x48;
            for (int i = 0; i < n; i++) {
                const uint32_t e = rec + base + 8 * i;
                const uint8_t idx = rd<uint8_t>(e);
                if (idx == 0xFF) { entry(i > 0, "", "", true, 0); continue; }
                const unsigned cost = rd<uint8_t>(e + 1);
                char c[16];
                snprintf(c, sizeof c, "%u", cost);
                entry(i > 0, ktext(9, first_attack + idx), c, (int)cost > mp, attack_elements(first_attack + idx));
            }
        }
        j += "]}";
        const unsigned at = (lc.top + lc.row) * (lc.cols ? lc.cols : 1) + lc.col;
        if (st == 5 && at < 320) { const uint16_t id = rd<uint16_t>(k_items + 6 * at); if (id < 128) help = ktext(2, id, 90); }
        else if (st == 0x18 && at < 8) { const uint8_t l = rd<uint8_t>(rec + 0xAC + at); if (l != 0x7F && l != 0xFF) help = ktext(1, 0x80u + l, 90); }
        else if (at < (st == 6 ? 56u : st == 7 ? 16u : 24u)) {
            const uint8_t idx = rd<uint8_t>(rec + (st == 6 ? 0x108 : st == 7 ? 0x2C8 : 0x348) + 8 * at);
            if (idx != 0xFF) help = ktext(1, (st == 6 ? 0u : st == 7 ? 0x38u : 0x48u) + idx, 90);
        }
    }
    if (!help.empty()) { j += ",\"help\":"; esc_append(j, help); }
    if (st == 0) {
        snprintf(b, sizeof b, ",\"tgt\":{\"cur\":%u,\"mode\":%u,\"mask\":%u,\"flags\":%u}", rd<uint8_t>(k_tgt_actor), rd<uint8_t>(k_tgt_mode),
                 rd<uint16_t>(k_tgt_mask), rd<uint16_t>(k_tgt_flags));
        j += b;
    }
    if (g.goal != G_NONE) j += ",\"busy\":1";
    return j + "},";
}

// Once per frame on the game thread (companion.cpp): one step toward the tapped goal.
extern "C" void ff7_bm_tick() {
    Steer &s = g;
    // A new goal (a tap, the D-pad's next move) replaces g while a button of the old one is still
    // down, and nothing let go of it: Down, then Up at once in the Limit list, and Down stayed held
    // through the rest of the battle, the rewards screen's hand running by itself, and the field.
    if (g_held && (s.goal == G_NONE || s.phase != 1)) {
        ff7_platform_pad_inject(0);
        g_held = false;
        if (s.goal != G_NONE) { s.phase = 2; s.timer = k_gap; }   // the game sees it up before the next press
    }
    if (ff7_booster_auto) auto_tick();        // its next move becomes the goal (#161)
    if (s.goal == G_NONE) return;
    if (s.phase == 1) {                       // holding a button
        if (--s.timer > 0) return;
        ff7_platform_pad_inject(0);
        g_held = false;
        if (s.final_press) { s.phase = 3; s.timer = k_settle; return; }
        s.phase = 2; s.timer = k_gap;
        return;
    }
    if (s.phase == 2 && --s.timer > 0) return;
    if (s.phase == 3) {                       // after the last press: did the game take it?
        if (--s.timer > 0) return;
        if (rd<int16_t>(k_state) != s.fin_st || rd<uint8_t>(k_slot) != s.fin_slot || ++s.fin_tries > k_final_tries) {
            s.goal = G_NONE;
            return;
        }
        ffnx_info("battle menu: the game ignored the press (an attack playing?), pressing again (%d)\n", s.fin_tries);
    }
    s.phase = 0;
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE || ++s.steps > k_max_steps) { s.goal = G_NONE; return; }
    const int st = rd<int16_t>(k_state);
    const int slot = rd<uint8_t>(k_slot);
    if (s.goal == G_BACK) { press(PAD_CANCEL, true); return; }
    if (st < 0 || slot >= 3) { s.goal = G_NONE; return; }
    if (s.slot0 < 0) s.slot0 = slot;
    else if (slot != s.slot0) { s.goal = G_NONE; return; }   // someone else's turn now
    switch (s.goal) {
    case G_CMD: {
        // the cursor on Change row (left of the commands) or Defend (right of them): back in first
        if (st == 2) { press(PAD_RIGHT, false); return; }
        if (st == 3) { press(PAD_LEFT, false); return; }
        if (st != 1) { s.goal = G_NONE; return; }
        const Cursor c = cursor(slot, 0);
        if ((int)c.col < s.a) { press(PAD_RIGHT, false); return; }
        if ((int)c.col > s.a) { press(PAD_LEFT, false); return; }
        if ((int)c.row < s.b) { press(PAD_DOWN, false); return; }
        if ((int)c.row > s.b) { press(PAD_UP, false); return; }
        press(PAD_OK, true);
        return;
    }
    case G_CHANGE: case G_DEFEND: {
        const int want = s.goal == G_CHANGE ? 2 : 3;
        if (st == want) { press(PAD_OK, true); return; }
        if (st != 1 && st != 2 && st != 3) { s.goal = G_NONE; return; }
        // Change is past the first column's left, Defend past the last column's right
        press(s.goal == G_CHANGE ? PAD_LEFT : PAD_RIGHT, false);
        return;
    }
    case G_LIST: {
        uint32_t block;
        if (st != s.state || !list_block(st, &block)) { s.goal = G_NONE; return; }
        const Cursor c = cursor(slot, block);
        const int cols = c.cols ? (int)c.cols : 1;
        const int want_row = s.a / cols, want_col = s.a % cols;
        const int row = (int)(c.top + c.row);
        if (row < want_row) { press(PAD_DOWN, false); return; }
        if (row > want_row) { press(PAD_UP, false); return; }
        if ((int)c.col < want_col) { press(PAD_RIGHT, false); return; }
        if ((int)c.col > want_col) { press(PAD_LEFT, false); return; }
        if (s.move_only) { s.goal = G_NONE; return; }
        press(PAD_OK, true);
        return;
    }
    case G_OK:                                // OK once, held and let go as any press (auto battle)
        if (s.steps > 1) { s.goal = G_NONE; return; }
        press(PAD_OK, false);
        return;
    case G_ALL: {
        // the action's L1 / R1 switch (target flag 8) to all, then OK
        if (st != 0 || !(rd<uint16_t>(k_tgt_flags) & 8)) { s.goal = G_NONE; return; }
        if (!(rd<uint8_t>(k_tgt_mode) & 4)) { if (++s.toggles > 6) { s.goal = G_NONE; return; } press(PAD_R1, false); return; }
        press(PAD_OK, true);
        return;
    }
    case G_TARGET: {
        // The hand is put on the target outright, then OK (#173: with three enemies and more the
        // presses below sent it back and forth between the others, and it could give up before it
        // got there). They stay for a target the game doesn't list, or a hand that doesn't stay.
        //
        // Which way the hand goes depends on where everyone stands: normally Up/Down within a side
        // (stopping at the ends) and Right to the other side, but a back attack mirrors that (Right
        // then moves between the party). The game also ignores presses while an attack plays. So
        // nothing is assumed: a direction is kept while it moves the hand; when it does nothing
        // twice, or only sends the hand back where it was, the next direction is tried
        // (Down, Up, Right, Left), for up to ~60 presses (about 11 s).
        if (st != 0) { s.goal = G_NONE; return; }
        // aimed at all (an All-linked spell starts that way): back to one first
        if ((rd<uint8_t>(k_tgt_mode) & 4) && (rd<uint16_t>(k_tgt_flags) & 8)) {
            if (++s.toggles > 6) { s.goal = G_NONE; return; }
            press(PAD_R1, false);
            return;
        }
        const int cur = rd<uint8_t>(k_tgt_actor);
        if (cur == s.a) { if (s.move_only) { s.goal = G_NONE; return; } press(PAD_OK, true); return; }
        if (s.direct < 3 && s.a >= 0 && s.a < 10 && !(rd<uint8_t>(k_tgt_mode) & 4)
            && (rd<uint16_t>(k_tgt_mask) >> s.a & 1)) {
            s.direct++;
            put_hand(s.a);
            s.phase = 2; s.timer = 3;                  // drawn there before OK, and checked again
            return;
        }
        if (s.dir == 0) {
            const bool want_party = s.a < 4, on_party = cur < 4;
            s.dir = want_party != on_party ? PAD_RIGHT : s.a > cur ? PAD_DOWN : PAD_UP;
        }
        bool turn = false;
        const bool arrived = s.target_last >= 0 && (s.target_last < 4) != (s.a < 4) && (cur < 4) == (s.a < 4);
        if (arrived) {                                 // just reached the wanted side: along it
            s.dir = s.a > cur ? PAD_DOWN : PAD_UP;
            s.same = 0;
        } else if (cur == s.target_last) {                    // the last press did nothing
            if (++s.same > 1) turn = true;             // twice: the end of the line (or blocked)
        } else {
            s.same = 0;
            if (cur == s.target_prev) turn = true;     // back where it was: this way only bounces
        }
        if (turn) {
            static const unsigned short order[4] = { PAD_DOWN, PAD_UP, PAD_RIGHT, PAD_LEFT };
            int k = 0;
            while (k < 4 && order[k] != s.dir) k++;
            s.dir = order[(k + 1) % 4];
            s.same = 0;
            if (++s.turns > 16) { s.goal = G_NONE; return; }
        }
        if (cur != s.target_last) { s.target_prev = s.target_last; s.target_last = cur; }
        if (++s.target_loop > 60) { s.goal = G_NONE; return; }
        press(s.dir, false);
        return;
    }
    default:
        s.goal = G_NONE;
    }
}

// ---- the D-pad in the bottom screen's battle menu ----------------------------------------
// With the battle menu on the bottom screen, the D-pad moved the game's own cursor, laid out
// as the game draws it on the top screen: the target hand by where everyone stands (Down could
// send it to the party's side, out of sight with the top screen's layout) and the spell list in
// the game's three columns with empty places kept, while the bottom screen lists the targets
// top to bottom and only the spells there are, one or two to a row. The cursor seemed to jump
// around (the maintainer, 2.0.21, Thunder). While the bottom screen draws the battle menu, the
// D-pad in a target or list choice now moves through the bottom screen's own order, and the
// game's cursor is steered there (as a tap is, without the OK). Left / Right still switch the
// target side as in the game; the command menu keeps the game's layout (the same on both).
namespace {
std::atomic<long long> g_layout_ms{0};   // when the bottom screen last drew the battle menu
std::atomic<int> g_layout_per{2};        // its list entries per row

void move_in_list(int st, int slot, unsigned short dir) {
    uint32_t block;
    if (!list_block(st, &block)) return;
    const std::vector<int> v = shown_entries(st, slot);
    if (v.empty()) return;
    int at;
    if (g.goal == G_LIST && g.move_only && g.state == st) at = g.a;   // presses add up while it steers
    else {
        const Cursor c = cursor(slot, block);
        const int cols = c.cols ? (int)c.cols : 1;
        at = (int)(c.top + c.row) * cols + (int)c.col;
    }
    int k = 0;
    while (k + 1 < (int)v.size() && v[k] < at) k++;                   // an empty place: the next entry
    const int per = g_layout_per.load() >= 2 ? 2 : 1;
    int to = k;
    if (dir & PAD_DOWN) to = k + per;
    else if (dir & PAD_UP) to = k - per;
    else if (dir & PAD_RIGHT) to = per == 2 && (k % 2) == 0 ? k + 1 : k;
    else if (dir & PAD_LEFT) to = per == 2 && (k % 2) == 1 ? k - 1 : k;
    if (to < 0 || to >= (int)v.size()) return;                         // the ends stay put
    Steer s;
    s.goal = G_LIST; s.a = v[to]; s.state = st; s.move_only = true;
    g = s;
}

void move_target(unsigned short dir) {
    const uint16_t mask = rd<uint16_t>(k_tgt_mask);
    std::vector<int> order;                                            // as the bottom screen lists them
    for (int a = 4; a < 10; a++) if (mask & (1u << a)) order.push_back(a);
    for (int a = 0; a < 3; a++) if (mask & (1u << a)) order.push_back(a);
    if (order.empty()) return;
    const int cur = rd<uint8_t>(k_tgt_actor);
    int k = 0;
    while (k < (int)order.size() && order[k] != cur) k++;
    if (k == (int)order.size()) k = 0;
    const int to = (dir & PAD_DOWN) ? k + 1 : k - 1;
    if (to < 0 || to >= (int)order.size()) return;
    // Not steered by presses: those searched the directions and the hand wandered over the
    // others first (the maintainer: "aiming is not working well").
    if (g.goal == G_TARGET) g.goal = G_NONE;
    put_hand(order[to]);
}
}  // namespace

// From CompanionView each time it draws the battle menu: its list entries per row.
extern "C" void ff7_bm_layout(int per) { g_layout_per.store(per); g_layout_ms.store(now_ms()); }

// The real pad's buttons on their way to the game (src/android/ff7_android_main.cpp): the
// D-pad taken over as above; everything else passes.
extern "C" unsigned short ff7_bm_filter_pad(unsigned short in) {
    static unsigned short prev = 0;
    static long long next_repeat = 0;
    const unsigned short dirs = in & (PAD_UP | PAD_DOWN | PAD_LEFT | PAD_RIGHT);
    const long long now = now_ms();
    struct game_mode *m = getmode_cached();
    bool active = now - g_layout_ms.load() < 500 && m && m->driver_mode == MODE_BATTLE;
    int st = -1, slot = 3;
    if (active) {
        st = rd<int16_t>(k_state);
        slot = rd<uint8_t>(k_slot);
        uint32_t block;
        const bool target = st == 0 && !(rd<uint8_t>(k_tgt_mode) & 4);   // one target (not all)
        active = slot < 3 && (target || list_block(st, &block));
        if (active && target && !(dirs & (PAD_UP | PAD_DOWN))) active = false;   // Left / Right: the game's
    }
    if (!active) { prev = dirs; return in; }
    unsigned short pressed = dirs & (unsigned short)~prev;
    if (pressed) next_repeat = now + 350;                              // held: repeats after 350 ms
    else if (dirs && dirs == prev && now >= next_repeat) { pressed = dirs; next_repeat = now + 110; }
    prev = dirs;
    if (pressed) {
        const int before = st == 0 ? rd<uint8_t>(k_tgt_actor) : -1;
        if (st == 0) move_target(pressed);
        else move_in_list(st, slot, pressed);
        static int logged = 0;
        if (logged < 40) {
            logged++;
            ffnx_info("battle menu D-pad %04X: window %d, target %d -> %d (mask %04X, mode %u), list goal %d\n", pressed, st, before,
                      st == 0 ? rd<uint8_t>(k_tgt_actor) : -1, rd<uint16_t>(k_tgt_mask), rd<uint8_t>(k_tgt_mode), g.goal == G_LIST ? g.a : -1);
        }
    }
    return in & (unsigned short)~(PAD_UP | PAD_DOWN | PAD_LEFT | PAD_RIGHT);
}
