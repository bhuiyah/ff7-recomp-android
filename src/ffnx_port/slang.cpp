// slang.cpp - RetroArch shader presets (.slangp) on the Vulkan and OpenGL ES renderers, through
// librashader (GitHub #114: "Support for advanced shaders ... RetroArch (libretro) shaders,
// perhaps using something like librashader"; #125: the OpenGL ES renderer too).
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
// rectangle (ff7_slang_rect, fractions of the screen). The OpenGL ES renderer
// (patches/bgfx/0011) calls record_gl() there instead: librashader's GL runtime (ES 3.x shaders)
// draws the passes into a texture the size of the picture, which is copied onto the screen's
// rectangle; the GL state it changes is put back. If anything fails the reason goes to
// the log and to ../slang/status.txt (the launcher shows it), and the game goes back to its
// own post pass.
#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <utility>
#include <vector>

#include <EGL/egl.h>
#include <GLES3/gl31.h>

#define LIBRA_RUNTIME_VULKAN
#define LIBRA_RUNTIME_OPENGL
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
struct Ff7SlangFrameGL {   // patches/bgfx/0011-slang-preset-hook-gl.patch
    uint32_t src;
    uint32_t srcFormat;
    uint32_t srcWidth, srcHeight;
    uint32_t dstFbo;
    uint32_t dstWidth, dstHeight;
};
extern int (*ff7_slang_record_gl)(const Ff7SlangFrameGL *);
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
    PFN_libra_gl_filter_chain_create gl_create;
    PFN_libra_gl_filter_chain_frame gl_frame;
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
            & sym(lib, api.gl_create, "libra_gl_filter_chain_create")
            & sym(lib, api.gl_frame, "libra_gl_filter_chain_frame")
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

// ---- OpenGL ES (#125) ----
libra_gl_filter_chain_t g_gl_chain = nullptr;
EGLContext g_gl_context = EGL_NO_CONTEXT;
GLuint g_gl_out = 0, g_gl_fbo = 0;   // the preset's output (the picture's size) and its framebuffer
uint32_t g_gl_out_w = 0, g_gl_out_h = 0;

const void *gl_proc(const char *name) {
    static void *gles = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
    if (gles)
        if (void *p = dlsym(gles, name)) return p;
    return reinterpret_cast<const void *>(eglGetProcAddress(name));
}

bool load_preset() {   // g_loaded from settings.txt's preset and parameters
    if (libra_error_t e = api.preset_create(g_preset.c_str(), &g_loaded)) {
        g_loaded = nullptr;
        return fail("the preset did not load", e);
    }
    for (auto &p : g_params)
        if (libra_error_t e = api.preset_set_param(&g_loaded, p.first.c_str(), p.second))
            fprintf(stderr, "[slang] parameter %s: %s\n", p.first.c_str(), message(e).c_str());
    return true;
}

// The GL state librashader changes and the renderer keeps cached: put back after each frame.
struct GlState {
    static constexpr int kUnits = 16;
    GLint drawFbo, readFbo, program, vao, arrayBuffer, unpackBuffer, renderbuffer, activeTexture;
    GLint uniformBuffer, ubo[8];
    GLint64 uboStart[8], uboSize[8];
    GLint tex[kUnits], sampler[kUnits];
    GLint viewport[4], scissor[4];
    GLboolean colorMask[4], depthMask;
    GLint unpackAlign, unpackRowLength, packAlign;
    void save() {
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawFbo);
        glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &readFbo);
        glGetIntegerv(GL_CURRENT_PROGRAM, &program);
        glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &vao);
        glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &arrayBuffer);
        glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpackBuffer);
        glGetIntegerv(GL_RENDERBUFFER_BINDING, &renderbuffer);
        glGetIntegerv(GL_ACTIVE_TEXTURE, &activeTexture);
        glGetIntegerv(GL_UNIFORM_BUFFER_BINDING, &uniformBuffer);
        for (int i = 0; i < 8; i++) {
            glGetIntegeri_v(GL_UNIFORM_BUFFER_BINDING, i, &ubo[i]);
            glGetInteger64i_v(GL_UNIFORM_BUFFER_START, i, &uboStart[i]);
            glGetInteger64i_v(GL_UNIFORM_BUFFER_SIZE, i, &uboSize[i]);
        }
        for (int i = 0; i < kUnits; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glGetIntegerv(GL_TEXTURE_BINDING_2D, &tex[i]);
            glGetIntegerv(GL_SAMPLER_BINDING, &sampler[i]);
        }
        glGetIntegerv(GL_VIEWPORT, viewport);
        glGetIntegerv(GL_SCISSOR_BOX, scissor);
        glGetBooleanv(GL_COLOR_WRITEMASK, colorMask);
        glGetBooleanv(GL_DEPTH_WRITEMASK, &depthMask);
        glGetIntegerv(GL_UNPACK_ALIGNMENT, &unpackAlign);
        glGetIntegerv(GL_UNPACK_ROW_LENGTH, &unpackRowLength);
        glGetIntegerv(GL_PACK_ALIGNMENT, &packAlign);
    }
    void restore() {
        for (int i = 0; i < kUnits; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(GL_TEXTURE_2D, tex[i]);
            glBindSampler(i, sampler[i]);
        }
        glActiveTexture(activeTexture);
        for (int i = 0; i < 8; i++) {
            if (ubo[i] && uboSize[i] > 0) glBindBufferRange(GL_UNIFORM_BUFFER, i, ubo[i], uboStart[i], uboSize[i]);
            else glBindBufferBase(GL_UNIFORM_BUFFER, i, ubo[i]);
        }
        glBindBuffer(GL_UNIFORM_BUFFER, uniformBuffer);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, arrayBuffer);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        glBindRenderbuffer(GL_RENDERBUFFER, renderbuffer);
        glUseProgram(program);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glScissor(scissor[0], scissor[1], scissor[2], scissor[3]);
        glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        glDepthMask(depthMask);
        glPixelStorei(GL_UNPACK_ALIGNMENT, unpackAlign);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, unpackRowLength);
        glPixelStorei(GL_PACK_ALIGNMENT, packAlign);
    }
};

int record_gl_frame(const Ff7SlangFrameGL *f) {
    EGLContext ctx = eglGetCurrentContext();
    if (g_gl_chain && ctx != g_gl_context) {
        // a new GL context (the app went to the background and came back): the old chain's
        // objects went with the old context. Not freed (that would delete this context's names).
        g_gl_chain = nullptr;
        g_gl_out = g_gl_fbo = 0;
        g_gl_out_w = g_gl_out_h = 0;
        fprintf(stderr, "[slang] new GL context: building the preset again\n");
    }
    if (!g_gl_chain) {
        if (!g_loaded && !load_preset()) return 0;
        filter_chain_gl_opt_t opt = {};
        opt.version = LIBRASHADER_CURRENT_VERSION;
        opt.glsl_version = 0;     // from the context: ES 3.x shaders
        opt.use_dsa = false;      // OpenGL 4.5 only
        opt.force_no_mipmaps = false;
        opt.disable_cache = true;
        if (libra_error_t e = api.gl_create(&g_loaded, gl_proc, &opt, &g_gl_chain)) {
            g_loaded = nullptr;
            g_gl_chain = nullptr;
            return fail("the preset's shaders did not build", e);
        }
        g_loaded = nullptr;   // the chain owns the preset now
        g_gl_context = ctx;
        g_frame = 0;
        status("on", "");
    }

    // the picture's rectangle on the screen, in GL's bottom-up pixels
    const int x = (int)(ff7_slang_rect[0] * f->dstWidth + 0.5f);
    const int yTop = (int)(ff7_slang_rect[1] * f->dstHeight + 0.5f);
    const int w = (int)(ff7_slang_rect[2] * f->dstWidth + 0.5f);
    const int h = (int)(ff7_slang_rect[3] * f->dstHeight + 0.5f);
    if (w <= 0 || h <= 0) return 0;
    const int y = (int)f->dstHeight - yTop - h;

    if (!g_gl_out || g_gl_out_w != (uint32_t)w || g_gl_out_h != (uint32_t)h) {
        if (g_gl_fbo) glDeleteFramebuffers(1, &g_gl_fbo);
        if (g_gl_out) glDeleteTextures(1, &g_gl_out);
        glGenTextures(1, &g_gl_out);
        glBindTexture(GL_TEXTURE_2D, g_gl_out);
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glGenFramebuffers(1, &g_gl_fbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, g_gl_fbo);
        glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g_gl_out, 0);
        g_gl_out_w = w;
        g_gl_out_h = h;
    }

    // The renderer's frame texture is mutable (glTexImage2D) with one level and the default
    // GL_TEXTURE_MAX_LEVEL of 1000, while librashader's samplers always use a mipmap min filter:
    // OpenGL ES then counts the texture as incomplete and every preset samples black. Its own
    // textures are immutable (glTexStorage) and complete.
    glBindTexture(GL_TEXTURE_2D, f->src);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);

    libra_image_gl_t in = {f->src, f->srcFormat, f->srcWidth, f->srcHeight};
    libra_image_gl_t out = {g_gl_out, GL_RGBA8, (uint32_t)w, (uint32_t)h};
    frame_gl_opt_t fo = {};
    fo.version = LIBRASHADER_CURRENT_VERSION;
    fo.frame_direction = 1;
    fo.total_subframes = 1;
    fo.current_subframe = 1;
    fo.frames_per_second = 60.0f;
    fo.brightness_nits = 200.0f;
    if (libra_error_t e = api.gl_frame(&g_gl_chain, g_frame++, in, out, nullptr, nullptr, &fo))
        return fail("a frame failed", e);

    glBindFramebuffer(GL_READ_FRAMEBUFFER, g_gl_fbo);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, f->dstFbo);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glBlitFramebuffer(0, 0, w, h, x, y, x + w, y + h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    return 1;
}

int record_gl(const Ff7SlangFrameGL *f) {
    if (g_failed) return 0;
    GlState st;
    st.save();
    const GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    int r = record_gl_frame(f);
    if (scissor) glEnable(GL_SCISSOR_TEST); else glDisable(GL_SCISSOR_TEST);
    st.restore();
    return r;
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
    if (!load_preset()) return;
    fprintf(stderr, "[slang] preset %s, %zu parameters changed\n", g_preset.c_str(), g_params.size());
    ff7_slang_record = record;
    ff7_slang_record_gl = record_gl;
}
