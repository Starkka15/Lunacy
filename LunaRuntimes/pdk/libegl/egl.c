/*
 * Lunacy's libEGL: the TouchPad's libEGL.so (Qualcomm's) as a PDK app saw it, for a PDK app
 * running under Lunacy (Docs/pdk.md, "EGL"). The PDK never published EGL headers - SDL
 * makes the one context and the one window surface - but the device's libEGL.so was there
 * to link, and the Android ports built with apkenv do: they look GL extensions up with
 * eglGetProcAddress. Here, as there, the context and surface are SDL's; this library
 * describes them and swaps them, and makes no others.
 *
 * What it answers was measured on the TouchPad (webOS 3.0.5) with
 * Workbench/probe/eglprobe, a PDK binary run from /tmp, GLES 1 and GLES 2 alike:
 *
 *   - no current display, context or surface until SDL_SetVideoMode makes a GL mode;
 *     then display 0x2, context 0x1, both surfaces 0x1. eglGetDisplay(EGL_DEFAULT_DISPLAY)
 *     is 0x1, not the current display; both work.
 *   - eglInitialize: 1.4. eglQueryString on no display: NULL, EGL_BAD_DISPLAY; an unknown
 *     name: NULL, EGL_BAD_PARAMETER. EGL_CLIENT_APIS answered the string "NULL".
 *   - eglQuerySurface: the mode's size; eglQueryContext(EGL_CONTEXT_CLIENT_VERSION): the
 *     GLES version SDL was asked for; EGL_CONFIG_ID 5.
 *   - eglGetProcAddress: NULL for core GL functions (glClear, and glCreateShader in a GLES 1
 *     context); the extension functions of the context's own GLES (glGenFramebuffersOES
 *     and glDrawTexiOES in GLES 1, nothing from libGLES_CM in GLES 2); before any context,
 *     GLES 1's; NULL for unknown names.
 *   - eglSwapBuffers on the current surface: EGL_TRUE; on EGL_NO_SURFACE: EGL_FALSE,
 *     EGL_BAD_SURFACE.
 *
 * Where the answer is the device's own (the vendor, its extension list) Lunacy gives its
 * own instead, as its libGLES_CM's glGetString does: "Lunacy", and only the EGL extensions
 * it implements, which is none. SDL's context and window surface are the ones the shell
 * shows; a context shared with SDL's, with a pbuffer, is another thread's view of the same
 * stream (eglCreateContext, below). Pixmaps fail with EGL_BAD_ALLOC.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>
#include <dlfcn.h>
#include <stdint.h>

typedef int32_t EGLint;
typedef unsigned int EGLBoolean;
typedef unsigned int EGLenum;
typedef void *EGLDisplay, *EGLConfig, *EGLContext, *EGLSurface, *EGLClientBuffer;
typedef void *EGLNativeDisplayType, *EGLNativeWindowType, *EGLNativePixmapType;

#define EGL_FALSE 0
#define EGL_TRUE 1
#define EGL_SUCCESS             0x3000
#define EGL_NOT_INITIALIZED     0x3001
#define EGL_BAD_ACCESS          0x3002
#define EGL_BAD_ALLOC           0x3003
#define EGL_BAD_ATTRIBUTE       0x3004
#define EGL_BAD_CONFIG          0x3005
#define EGL_BAD_CONTEXT         0x3006
#define EGL_BAD_DISPLAY         0x3008
#define EGL_BAD_MATCH           0x3009
#define EGL_BAD_PARAMETER       0x300C
#define EGL_BAD_SURFACE         0x300D
#define EGL_CONFIG_ID           0x3028
#define EGL_HEIGHT              0x3056
#define EGL_WIDTH               0x3057
#define EGL_VENDOR              0x3053
#define EGL_VERSION             0x3054
#define EGL_EXTENSIONS          0x3055
#define EGL_CLIENT_APIS         0x308D
#define EGL_DRAW                0x3059
#define EGL_READ                0x305A
#define EGL_CONTEXT_CLIENT_VERSION 0x3098
#define EGL_OPENGL_ES_API       0x30A0
#define EGL_NONE                0x3038

#define DEFAULT_DISPLAY ((EGLDisplay)1)
#define CURRENT_DISPLAY ((EGLDisplay)2)
#define THE_CONTEXT     ((EGLContext)1)
#define THE_SURFACE     ((EGLSurface)1)
#define THE_CONFIG      ((EGLConfig)5)

/* Per thread, by the kernel's thread id: apkenv's ports call here from bionic threads, whose
   thread register is bionic's, so glibc's __thread isn't theirs (libgles/client_transport.h). */
#include <sys/syscall.h>
#include <unistd.h>
#define THREADS 32
static struct { long tid; EGLint error; EGLContext context; EGLSurface surface; } threads[THREADS];
static int thread_count;
static int thread_slot(void)
{
	long tid = syscall(SYS_gettid);
	for (int i = 0; i < thread_count; i++) if (threads[i].tid == tid) return i;
	int i = thread_count < THREADS ? __sync_fetch_and_add(&thread_count, 1) : THREADS - 1;
	if (i >= THREADS) i = THREADS - 1;
	threads[i].tid = tid; threads[i].error = 0x3000; threads[i].context = NULL; threads[i].surface = NULL;
	return i;
}
static EGLBoolean fail(EGLint e) { threads[thread_slot()].error = e; return EGL_FALSE; }
static EGLBoolean ok(void) { threads[thread_slot()].error = 0x3000; return EGL_TRUE; }

/* SDL is in the process (a PDK app links it); looked up rather than linked, so the library
   loads in any order. SDL_Surface's flags and size are its first fields after the format. */
/* The global scope first; then Lunacy's SDL by name, already loaded (RTLD_NOLOAD): a program
   that loads its engine with dlopen and RTLD_LOCAL (Half-Life's xash3d) keeps SDL out of the
   global scope, and its renderer reaches EGL through a private dlopen of libGLES_CM. */
static void *sdl_sym(const char *name)
{
	void *f = dlsym(RTLD_DEFAULT, name);
	if (!f) {
		void *h = dlopen("libSDL-1.2.so.0", RTLD_LAZY | RTLD_NOLOAD);
		if (h) { f = dlsym(h, name); dlclose(h); }
	}
	return f;
}
typedef struct { uint32_t flags; void *format; int w, h; } sdl_surface_head;
#define SDL_OPENGL 0x00000002
static sdl_surface_head *gl_screen(void)
{
	static sdl_surface_head *(*get)(void);
	if (!get) *(void **)&get = sdl_sym("SDL_GetVideoSurface");
	sdl_surface_head *s = get ? get() : NULL;
	return s && (s->flags & SDL_OPENGL) ? s : NULL;
}
/* The GLES version SDL was asked for (Palm's SDL_GL_CONTEXT_MAJOR_VERSION, 17), as Lunacy's
   SDL driver keeps it. Read directly: SDL_GL_GetAttribute dereferences the video device,
   which isn't there before SDL_Init, and apkenv asks eglGetProcAddress that early (the
   TouchPad answered it, with GLES 1's functions). */
static int gles_major(void)
{
	static int *major;
	if (!major) major = (int *)sdl_sym("LUNACY_gl_major");
	return major && *major == 2 ? 2 : 1;
}

static int valid_display(EGLDisplay d) { return d == DEFAULT_DISPLAY || d == CURRENT_DISPLAY; }

EGLint eglGetError(void) { int i = thread_slot(); EGLint e = threads[i].error; threads[i].error = EGL_SUCCESS; return e; }

EGLDisplay eglGetDisplay(EGLNativeDisplayType id) { (void)id; ok(); return DEFAULT_DISPLAY; }

EGLBoolean eglInitialize(EGLDisplay d, EGLint *major, EGLint *minor)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (major) *major = 1;
	if (minor) *minor = 4;
	return ok();
}

EGLBoolean eglTerminate(EGLDisplay d) { return valid_display(d) ? ok() : fail(EGL_BAD_DISPLAY); }

const char *eglQueryString(EGLDisplay d, EGLint name)
{
	if (!valid_display(d)) { fail(EGL_BAD_DISPLAY); return NULL; }
	switch (name) {
	case EGL_VENDOR: ok(); return "Lunacy";
	case EGL_VERSION: ok(); return "1.4";
	case EGL_EXTENSIONS: ok(); return "";
	case EGL_CLIENT_APIS: ok(); return "NULL";
	}
	fail(EGL_BAD_PARAMETER);
	return NULL;
}

EGLDisplay eglGetCurrentDisplay(void) { ok(); return gl_screen() ? CURRENT_DISPLAY : NULL; }
/* The background contexts and pbuffers (below): handles of their own ranges. */
#define BACKGROUND(c) ((uintptr_t)(c) >= 0x100 && (uintptr_t)(c) < 0x200)
#define PBUFFER(s) ((uintptr_t)(s) >= 0x200 && (uintptr_t)(s) < 0x300)
static int backgrounds, pbuffers;

EGLContext eglGetCurrentContext(void)
{
	int i = thread_slot(); ok();
	if (threads[i].context) return threads[i].context;
	return gl_screen() ? THE_CONTEXT : NULL;
}
EGLSurface eglGetCurrentSurface(EGLint which)
{
	if (which != EGL_DRAW && which != EGL_READ) { fail(EGL_BAD_PARAMETER); return NULL; }
	int i = thread_slot(); ok();
	if (threads[i].context) return threads[i].surface;
	return gl_screen() ? THE_SURFACE : NULL;
}

EGLBoolean eglBindAPI(EGLenum api) { return api == EGL_OPENGL_ES_API ? ok() : fail(EGL_BAD_PARAMETER); }
EGLenum eglQueryAPI(void) { ok(); return EGL_OPENGL_ES_API; }

EGLBoolean eglQuerySurface(EGLDisplay d, EGLSurface s, EGLint attr, EGLint *value)
{
	sdl_surface_head *screen = gl_screen();
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (PBUFFER(s)) {
		switch (attr) { case EGL_WIDTH: case EGL_HEIGHT: *value = 1; return ok(); case EGL_CONFIG_ID: *value = 5; return ok(); }
		return fail(EGL_BAD_ATTRIBUTE);
	}
	if (s != THE_SURFACE || !screen) return fail(EGL_BAD_SURFACE);
	switch (attr) {
	case EGL_WIDTH: *value = screen->w; return ok();
	case EGL_HEIGHT: *value = screen->h; return ok();
	case EGL_CONFIG_ID: *value = 5; return ok();
	}
	return fail(EGL_BAD_ATTRIBUTE);
}

EGLBoolean eglQueryContext(EGLDisplay d, EGLContext c, EGLint attr, EGLint *value)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (!BACKGROUND(c) && (c != THE_CONTEXT || !gl_screen())) return fail(EGL_BAD_CONTEXT);
	switch (attr) {
	case EGL_CONTEXT_CLIENT_VERSION: *value = gles_major(); return ok();
	case EGL_CONFIG_ID: *value = 5; return ok();
	}
	return fail(EGL_BAD_ATTRIBUTE);
}

/* One config, SDL's: the 27 the TouchPad listed were its driver's, for contexts it could
   make; Lunacy makes none here. */
EGLBoolean eglGetConfigs(EGLDisplay d, EGLConfig *configs, EGLint size, EGLint *num)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (!num) return fail(EGL_BAD_PARAMETER);
	*num = configs ? (size > 0 ? 1 : 0) : 1;
	if (configs && size > 0) configs[0] = THE_CONFIG;
	return ok();
}

EGLBoolean eglChooseConfig(EGLDisplay d, const EGLint *attrs, EGLConfig *configs, EGLint size, EGLint *num)
{
	(void)attrs;
	return eglGetConfigs(d, configs, size, num);
}

EGLBoolean eglGetConfigAttrib(EGLDisplay d, EGLConfig c, EGLint attr, EGLint *value)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (c != THE_CONFIG) return fail(EGL_BAD_CONFIG);
	switch (attr) {
	case EGL_CONFIG_ID: *value = 5; return ok();
	case 0x3020: *value = 32; return ok();                         /* EGL_BUFFER_SIZE */
	case 0x3021: case 0x3022: case 0x3023: case 0x3024: *value = 8; return ok();   /* alpha, blue, green, red */
	case 0x3025: *value = 16; return ok();                         /* EGL_DEPTH_SIZE */
	case 0x3026: *value = 8; return ok();                          /* EGL_STENCIL_SIZE */
	case 0x3033: *value = 0x5; return ok();                        /* EGL_SURFACE_TYPE: window, pbuffer */
	case 0x3040: *value = gles_major() == 2 ? 0x4 : 0x1; return ok();   /* EGL_RENDERABLE_TYPE */
	}
	*value = 0;
	return ok();
}

/*
 * SDL's one context and window surface, which Lunacy's SDL asks for through these as Palm's
 * did (sdl-lunacy/SDL_lunacyvideo.c); and a context shared with it, current on a thread with
 * a pbuffer, as the TouchPad's driver gave apkenv for a port's loading thread. apkenv catches
 * SDL's eglCreateContext (its EGL shim) and makes the shared one from it; with none, it queued
 * the loading thread's texture calls and replayed them on the drawing thread a frame at a time,
 * and a frame drawn between a texture's bind and its upload put the image into whatever the
 * frame left bound (Cut the Rope HD's menu icons and level backgrounds white, the Slate,
 * 2026-11-28). A shared context's calls go into the same stream as SDL's; the GL client keeps
 * each thread's bindings apart, so they act as another context's (libgles, "threads").
 */
EGLContext eglCreateContext(EGLDisplay d, EGLConfig c, EGLContext share, const EGLint *attrs)
{
	(void)c; (void)attrs;
	if (!valid_display(d)) { fail(EGL_BAD_DISPLAY); return NULL; }
	if (!share) { ok(); return THE_CONTEXT; }
	if (share != THE_CONTEXT && !BACKGROUND(share)) { fail(EGL_BAD_CONTEXT); return NULL; }
	if (backgrounds >= 0x100) { fail(EGL_BAD_ALLOC); return NULL; }
	ok();
	return (EGLContext)(uintptr_t)(0x100 + __sync_fetch_and_add(&backgrounds, 1));
}
EGLSurface eglCreateWindowSurface(EGLDisplay d, EGLConfig c, EGLNativeWindowType w, const EGLint *attrs)
{
	(void)c; (void)w; (void)attrs;
	if (!valid_display(d)) { fail(EGL_BAD_DISPLAY); return NULL; }
	ok();
	return THE_SURFACE;
}
EGLSurface eglCreatePbufferSurface(EGLDisplay d, EGLConfig c, const EGLint *attrs)
{
	(void)c; (void)attrs;
	if (!valid_display(d)) { fail(EGL_BAD_DISPLAY); return NULL; }
	if (pbuffers >= 0x100) { fail(EGL_BAD_ALLOC); return NULL; }
	ok();
	return (EGLSurface)(uintptr_t)(0x200 + __sync_fetch_and_add(&pbuffers, 1));
}
EGLSurface eglCreatePixmapSurface(EGLDisplay d, EGLConfig c, EGLNativePixmapType p, const EGLint *attrs)
{
	(void)c; (void)p; (void)attrs;
	if (!valid_display(d)) { fail(EGL_BAD_DISPLAY); return NULL; }
	fail(EGL_BAD_ALLOC);
	return NULL;
}
EGLSurface eglCreatePbufferFromClientBuffer(EGLDisplay d, EGLenum t, EGLClientBuffer b, EGLConfig c, const EGLint *attrs)
{
	(void)t; (void)b;
	return eglCreatePixmapSurface(d, c, NULL, attrs);
}
/* SDL's context and surface last as long as the app; destroying them does nothing. */
EGLBoolean eglDestroyContext(EGLDisplay d, EGLContext c)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	return c == THE_CONTEXT || BACKGROUND(c) ? ok() : fail(EGL_BAD_CONTEXT);
}
EGLBoolean eglDestroySurface(EGLDisplay d, EGLSurface s)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	return s == THE_SURFACE || PBUFFER(s) ? ok() : fail(EGL_BAD_SURFACE);
}

/* What's current is kept per thread, for eglGetCurrentContext; the stream is the same one. */
EGLBoolean eglMakeCurrent(EGLDisplay d, EGLSurface draw, EGLSurface read, EGLContext c)
{
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	int i = thread_slot();
	if (!c) { threads[i].context = NULL; threads[i].surface = NULL; return ok(); }
	if (c != THE_CONTEXT && !BACKGROUND(c)) return fail(EGL_BAD_CONTEXT);
	if ((draw != THE_SURFACE && !PBUFFER(draw)) || (read != THE_SURFACE && !PBUFFER(read))) return fail(EGL_BAD_SURFACE);
	threads[i].context = c; threads[i].surface = draw;
	return ok();
}

EGLBoolean eglSwapBuffers(EGLDisplay d, EGLSurface s)
{
	static void (*swap)(void);
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	if (PBUFFER(s)) return ok();
	if (s != THE_SURFACE || !gl_screen()) return fail(EGL_BAD_SURFACE);
	if (!swap) *(void **)&swap = sdl_sym("SDL_GL_SwapBuffers");
	if (swap) swap();
	return ok();
}

/* The TouchPad's eglSwapInterval ended the probe's process; the shell paces the stream
   (one frame in flight), so the interval is accepted and the pacing is the shell's. */
EGLBoolean eglSwapInterval(EGLDisplay d, EGLint interval)
{
	(void)interval;
	return valid_display(d) ? ok() : fail(EGL_BAD_DISPLAY);
}

EGLBoolean eglSurfaceAttrib(EGLDisplay d, EGLSurface s, EGLint attr, EGLint value)
{
	(void)attr; (void)value;
	if (!valid_display(d)) return fail(EGL_BAD_DISPLAY);
	return s == THE_SURFACE ? fail(EGL_BAD_ATTRIBUTE) : fail(EGL_BAD_SURFACE);
}
EGLBoolean eglBindTexImage(EGLDisplay d, EGLSurface s, EGLint buffer) { (void)buffer; return eglSurfaceAttrib(d, s, 0, 0) ? ok() : fail(EGL_BAD_MATCH); }
EGLBoolean eglReleaseTexImage(EGLDisplay d, EGLSurface s, EGLint buffer) { return eglBindTexImage(d, s, buffer); }
EGLBoolean eglCopyBuffers(EGLDisplay d, EGLSurface s, EGLNativePixmapType p) { (void)s; (void)p; return valid_display(d) ? fail(EGL_BAD_MATCH) : fail(EGL_BAD_DISPLAY); }

/* The stream is ordered: what the app sent is drawn before anything it sends after. */
EGLBoolean eglWaitClient(void) { return ok(); }
EGLBoolean eglWaitGL(void) { return ok(); }
EGLBoolean eglWaitNative(EGLint engine) { (void)engine; return ok(); }
EGLBoolean eglReleaseThread(void) { return ok(); }

/* The extension functions of the context's own GLES, from the client library that serves
   it. A core function's name has no vendor suffix: NULL, as on the device. */
static int extension_name(const char *n)
{
	static const char *suffixes[] = { "OES", "EXT", "IMG", "AMD", "QCOM", "ARB", "KHR", "NV", "APPLE", "ANGLE", NULL };
	size_t len = strlen(n);
	for (int i = 0; suffixes[i]; i++) {
		size_t s = strlen(suffixes[i]);
		if (len > s && strcmp(n + len - s, suffixes[i]) == 0) return 1;
	}
	return 0;
}

void (*eglGetProcAddress(const char *name))(void)
{
	void (*f)(void) = NULL;
	if (!name || strncmp(name, "gl", 2) != 0 || name[2] < 'A' || name[2] > 'Z' || !extension_name(name)) return NULL;
	const char *lib = gles_major() == 2 ? "libGLESv2.so" : "libGLES_CM.so";
	void *h = dlopen(lib, RTLD_LAZY | RTLD_NOLOAD);
	if (!h) h = dlopen(lib, RTLD_LAZY);
	if (h) *(void **)&f = dlsym(h, name);
	return f;
}
