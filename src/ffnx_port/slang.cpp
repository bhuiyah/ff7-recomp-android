// slang.cpp - RetroArch shader presets (.slangp) on the Vulkan renderer, through librashader
// (GitHub #114: "Support for advanced shaders ... RetroArch (libretro) shaders, perhaps using
// something like librashader").
//
// The launcher (Settings > Display > RetroArch shader) writes ../slang/settings.txt:
//   preset=<absolute path of a .slangp>
//   param <name>=<value>          (any number: the preset's parameters the player changed)
// librashader.so ships in the APK (tools/build_librashader.sh) and is opened here with dlopen.
//
// Each frame FFNx's renderer (renderFrame) clears the screen, sets ff7_slang_texture to the
// game's frame and touches the view ff7_slang_view. The Vulkan renderer (patches/bgfx/0010)
// ends its render pass there and calls record() with the frame (SHADER_READ_ONLY) and the
// screen's image (COLOR_ATTACHMENT): the preset's passes draw the frame into the picture's
// rectangle (ff7_slang_rect, fractions of the screen). If anything fails the reason goes to
// the log and to ../slang/status.txt (the launcher shows it), and the game goes back to its
// own post pass.
#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <utility>
#include <vector>

#define LIBRA_RUNTIME_VULKAN
#include "../third_party/librashader/librashader.h"
#undef fopen   // ffnx_prelude.h's guest-path fopen: host paths here (settings.txt, status.txt)

extern "C" {
struct Ff7SlangFrame {   // patches/bgfx/0010-slang-preset-hook.patch
    VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice device;
    VkQueue queue;
    PFN_vkGetInstanceProcAddr get;
    VkCommandBuffer cmd;
    VkImage src;
    VkFormat srcFormat;
    uint32_t srcWidth, srcHeight;
    VkImage dst;
    VkFormat dstFormat;
    uint32_t dstWidth, dstHeight;
    uint32_t framesInFlight;
};
extern int (*ff7_slang_record)(const Ff7SlangFrame *);
extern uint16_t ff7_slang_view;
extern uint16_t ff7_slang_texture;
float ff7_slang_rect[4] = {0.0f, 0.0f, 1.0f, 1.0f};   // x, y, width, height: fractions of the screen
}

namespace {
struct Api {
    PFN_libra_preset_create preset_create;
    PFN_libra_preset_free preset_free;
    PFN_libra_preset_set_param preset_set_param;
    PFN_libra_vk_filter_chain_create_deferred create;
    PFN_libra_vk_filter_chain_frame frame;
    PFN_libra_vk_filter_chain_free chain_free;
    PFN_libra_error_write error_write;
    PFN_libra_error_free_string error_free_string;
    PFN_libra_error_free error_free;
} api;

std::string g_preset;
std::vector<std::pair<std::string, float>> g_params;
libra_shader_preset_t g_loaded = nullptr;
libra_vk_filter_chain_t g_chain = nullptr;
VkDevice g_device = VK_NULL_HANDLE;
size_t g_frame = 0;
bool g_failed = false;

void status(const char *what, const std::string &detail) {
    fprintf(stderr, "[slang] %s%s%s\n", what, detail.empty() ? "" : ": ", detail.c_str());
    if (FILE *f = fopen("../slang/status.txt", "wb")) {
        fprintf(f, "%s\n%s\n%s\n", what, g_preset.c_str(), detail.c_str());
        fclose(f);
    }
}

std::string message(libra_error_t err) {
    std::string s = "unknown error";
    char *text = nullptr;
    if (api.error_write && api.error_write(err, &text) == 0 && text) {
        s = text;
        api.error_free_string(&text);
    }
    api.error_free(&err);
    return s;
}

bool fail(const char *what, libra_error_t err) {
    status(what, message(err));
    g_failed = true;
    return false;
}

template <class T> bool sym(void *lib, T &fn, const char *name) {
    fn = reinterpret_cast<T>(dlsym(lib, name));
    if (!fn) fprintf(stderr, "[slang] librashader.so has no %s\n", name);
    return fn != nullptr;
}

bool load_api() {
    void *lib = dlopen("librashader.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        status("off", std::string("librashader.so did not load: ") + dlerror());
        return false;
    }
    bool ok = sym(lib, api.preset_create, "libra_preset_create")
            & sym(lib, api.preset_free, "libra_preset_free")
            & sym(lib, api.preset_set_param, "libra_preset_set_param")
            & sym(lib, api.create, "libra_vk_filter_chain_create_deferred")
            & sym(lib, api.frame, "libra_vk_filter_chain_frame")
            & sym(lib, api.chain_free, "libra_vk_filter_chain_free")
            & sym(lib, api.error_write, "libra_error_write")
            & sym(lib, api.error_free_string, "libra_error_free_string")
            & sym(lib, api.error_free, "libra_error_free");
    if (!ok) status("off", "librashader.so is missing functions");
    return ok;
}

int record(const Ff7SlangFrame *f) {
    if (g_failed) return 0;
    if (g_chain && f->device != g_device) {   // a new device: the old chain's objects are gone with it
        g_chain = nullptr;
        status("off", "the Vulkan device changed");
        g_failed = true;
        return 0;
    }
    if (!g_chain) {
        libra_device_vk_t dev = {};
        dev.physical_device = f->physical;
        dev.instance = f->instance;
        dev.device = f->device;
        dev.queue = f->queue;
        dev.entry = f->get;
        filter_chain_vk_opt_t opt = {};
        opt.version = LIBRASHADER_CURRENT_VERSION;
        opt.frames_in_flight = f->framesInFlight + 1;
        opt.force_no_mipmaps = false;
        opt.use_dynamic_rendering = false;   // render passes: Vulkan 1.1 phones lack dynamic rendering
        opt.disable_cache = true;            // no writable cache folder of librashader's own here
        if (libra_error_t e = api.create(&g_loaded, dev, f->cmd, &opt, &g_chain)) {
            g_loaded = nullptr;
            g_chain = nullptr;
            return fail("the preset's shaders did not build", e);
        }
        g_loaded = nullptr;   // the chain owns the preset now
        g_device = f->device;
        g_frame = 0;
        status("on", "");
    }

    libra_image_vk_t in = {f->src, f->srcFormat, f->srcWidth, f->srcHeight};
    libra_image_vk_t out = {f->dst, f->dstFormat, f->dstWidth, f->dstHeight};
    libra_viewport_t vp;
    vp.x = ff7_slang_rect[0] * f->dstWidth;
    vp.y = ff7_slang_rect[1] * f->dstHeight;
    vp.width = (uint32_t)(ff7_slang_rect[2] * f->dstWidth + 0.5f);
    vp.height = (uint32_t)(ff7_slang_rect[3] * f->dstHeight + 0.5f);
    if (vp.width == 0 || vp.height == 0) return 0;
    frame_vk_opt_t fo = {};
    fo.version = LIBRASHADER_CURRENT_VERSION;
    fo.frame_direction = 1;
    fo.total_subframes = 1;
    fo.current_subframe = 1;
    fo.frames_per_second = 60.0f;
    if (libra_error_t e = api.frame(&g_chain, f->cmd, g_frame++, in, out, &vp, nullptr, &fo))
        return fail("a frame failed", e);
    return 1;
}
}  // namespace

// The renderer asks each frame: draw through the preset? (false once it failed)
extern "C" int ff7_slang_active(void) { return ff7_slang_record != nullptr && !g_failed; }

void slang_init() {
    FILE *f = fopen("../slang/settings.txt", "rb");
    if (!f) return;
    char line[2048];
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "preset=", 7)) g_preset = line + 7;
        else if (!strncmp(line, "param ", 6)) {
            if (char *eq = strchr(line + 6, '=')) {
                *eq = 0;
                g_params.emplace_back(line + 6, (float)atof(eq + 1));
            }
        }
    }
    fclose(f);
    if (g_preset.empty()) return;
    if (!load_api()) return;
    if (libra_error_t e = api.preset_create(g_preset.c_str(), &g_loaded)) {
        fail("the preset did not load", e);
        return;
    }
    for (auto &p : g_params)
        if (libra_error_t e = api.preset_set_param(&g_loaded, p.first.c_str(), p.second))
            fprintf(stderr, "[slang] parameter %s: %s\n", p.first.c_str(), message(e).c_str());
    fprintf(stderr, "[slang] preset %s, %zu parameters changed\n", g_preset.c_str(), g_params.size());
    ff7_slang_record = record;
}
