/*
 * ATC (GL_AMD_compressed_ATC_texture, Qualcomm's "ATITC") decoded in the shell, for GPUs
 * that haven't it.
 *
 * The TouchPad's Adreno 220 read ATC in hardware, and some PDK games ship their textures in
 * it only (Need for Speed Hot Pursuit: GL_ATC_RGB_AMD and GL_ATC_RGBA_EXPLICIT_ALPHA_AMD).
 * Mali, PowerVR, Tegra and SwiftShader refuse the formats and the texture stays white.
 * gl_server.c passes the upload through when the driver lists the extension, and otherwise
 * decodes it here to RGBA8 and uploads that, as it does PVRTC (pvrtc.h).
 *
 * The format: 4 x 4 pixel blocks, row by row. A colour block is 8 bytes: two colours, then a
 * 2-bit index per pixel (pixel y*4+x in bits 2i..2i+1, little-endian). The first colour is
 * RGB555 with bit 15 as the mode; the second is RGB565. Mode 0 indexes C0, 2/3 C0 + 1/3 C1,
 * 1/3 C0 + 2/3 C1, C1; mode 1 indexes black, C0 - C1/4, C0, C1. The RGBA formats put 8 bytes
 * of alpha before the colour block: explicit, 4 bits a pixel (as DXT3), or interpolated, two
 * end values and a 3-bit index a pixel (as DXT5).
 */
#ifndef ATC_H
#define ATC_H

#define ATC_RGB                   0x8C92
#define ATC_RGBA_EXPLICIT_ALPHA   0x8C93
#define ATC_RGBA_INTERP_ALPHA     0x87EE

static int atc_is_format(unsigned f) { return f == ATC_RGB || f == ATC_RGBA_EXPLICIT_ALPHA || f == ATC_RGBA_INTERP_ALPHA; }

static int atc_x5(int v) { return (v << 3) | (v >> 2); }
static int atc_x6(int v) { return (v << 2) | (v >> 4); }

static void atc_colors(const uint8_t *b, uint8_t pal[4][3])
{
	unsigned c0 = b[0] | (b[1] << 8), c1 = b[2] | (b[3] << 8);
	int r0 = atc_x5((c0 >> 10) & 31), g0 = atc_x5((c0 >> 5) & 31), b0 = atc_x5(c0 & 31);
	int r1 = atc_x5((c1 >> 11) & 31), g1 = atc_x6((c1 >> 5) & 63), b1 = atc_x5(c1 & 31);
	int c[2][3] = { { r0, g0, b0 }, { r1, g1, b1 } };
	for (int k = 0; k < 3; k++) {
		if (c0 & 0x8000) {
			int d = c[0][k] - c[1][k] / 4;
			pal[0][k] = 0;
			pal[1][k] = (uint8_t)(d < 0 ? 0 : d);
			pal[2][k] = (uint8_t)c[0][k];
		} else {
			pal[0][k] = (uint8_t)c[0][k];
			pal[1][k] = (uint8_t)((2 * c[0][k] + c[1][k] + 1) / 3);
			pal[2][k] = (uint8_t)((c[0][k] + 2 * c[1][k] + 1) / 3);
		}
		pal[3][k] = (uint8_t)c[1][k];
	}
}

static uint64_t atc_u64(const uint8_t *b)
{
	uint64_t v = 0;
	for (int i = 7; i >= 0; i--) v = (v << 8) | b[i];
	return v;
}

/* The block's 16 alpha values, from its 8 alpha bytes. */
static void atc_alpha(const uint8_t *b, int interp, uint8_t a[16])
{
	uint64_t v = atc_u64(b);
	if (!interp) {
		for (int i = 0; i < 16; i++) a[i] = (uint8_t)(((v >> (4 * i)) & 15) * 17);
		return;
	}
	int a0 = b[0], a1 = b[1], t[8];
	t[0] = a0; t[1] = a1;
	if (a0 > a1) for (int i = 1; i < 7; i++) t[i + 1] = ((7 - i) * a0 + i * a1 + 3) / 7;
	else { for (int i = 1; i < 5; i++) t[i + 1] = ((5 - i) * a0 + i * a1 + 2) / 5; t[6] = 0; t[7] = 255; }
	for (int i = 0; i < 16; i++) a[i] = (uint8_t)t[(v >> (16 + 3 * i)) & 7];
}

/* A decoded w x h level as RGBA8, or NULL. */
static uint8_t *atc_decode(const uint8_t *data, size_t size, int w, int h, unsigned format)
{
	int bs = format == ATC_RGB ? 8 : 16;
	size_t wb = (size_t)(w + 3) / 4, hb = (size_t)(h + 3) / 4;
	if (w <= 0 || h <= 0 || size < wb * hb * bs) return NULL;
	uint8_t *out = malloc((size_t)w * h * 4);
	if (!out) return NULL;
	for (size_t by = 0; by < hb; by++) for (size_t bx = 0; bx < wb; bx++) {
		const uint8_t *blk = data + (by * wb + bx) * bs;
		uint8_t a[16], pal[4][3];
		if (bs == 16) { atc_alpha(blk, format == ATC_RGBA_INTERP_ALPHA, a); blk += 8; }
		else memset(a, 255, sizeof a);
		atc_colors(blk, pal);
		uint32_t idx = blk[4] | (blk[5] << 8) | (blk[6] << 16) | ((uint32_t)blk[7] << 24);
		for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) {
			size_t px = bx * 4 + x, py = by * 4 + y;
			if (px >= (size_t)w || py >= (size_t)h) continue;
			int i = y * 4 + x, p = (idx >> (2 * i)) & 3;
			uint8_t *o = out + (py * w + px) * 4;
			o[0] = pal[p][0]; o[1] = pal[p][1]; o[2] = pal[p][2]; o[3] = a[i];
		}
	}
	return out;
}

#endif
