package com.hannes.canvas.engine

object Shaders {
    /** Quad covering a rectangle (uRect) in the coordinate space of uMvp. */
    const val RECT_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
uniform mat4 uMvp;
uniform vec4 uRect;
out vec2 vDoc;
void main() {
    vec2 p = uRect.xy + aPos * uRect.zw;
    vDoc = p;
    gl_Position = uMvp * vec4(p, 0.0, 1.0);
}
"""

    const val SOLID_FS = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 o;
void main() { o = uColor; }
"""

    /** Pigment-like color mixing, shared by the paint, smudge and stroke shaders. */
    const val PIGMENT_LIB = """
// Pigment-like (subtractive) mixing: weighted geometric mean, so yellow + blue gives green
vec3 pigmentMix(vec3 a, vec3 b, float t) {
    return exp(mix(log(max(a, vec3(0.02))), log(max(b, vec3(0.02))), clamp(t, 0.0, 1.0)));
}

// premultiplied; paper (transparent) blends normally
vec4 paintMix(vec4 a, vec4 b, float t) {
    float al = mix(a.a, b.a, t);
    if (a.a < 0.002 || b.a < 0.002 || al < 0.0001) return mix(a, b, t);
    float tw = t * b.a / al;
    return vec4(pigmentMix(a.rgb / a.a, b.rgb / b.a, tw) * al, al);
}
"""

    /**
     * Shared by the live composite and the bake: turns the stroke coverage into paint
     * (wet edges, granulation, pigment variation, transparent glazing) and applies it
     * to a layer pixel. All colors premultiplied.
     */
    const val STROKE_LIB = """
uniform sampler2D uStroke;
uniform sampler2D uPred;
uniform int uUsePred;
uniform vec2 uDocSize;
uniform int uStrokeMode;   // 0 none, 1 paint, 2 erase
uniform vec4 uStrokeColor; // rgb straight color, a = stroke opacity
uniform int uAlphaLock;
uniform sampler2D uColorBuf; // per-dab stroke color (premultiplied), if uColorDyn == 1
uniform int uColorDyn;
uniform int uMultiply;     // 1 transparent glaze (multiply), 2 pigment layering (colored pencil)
uniform float uWetEdges;
uniform float uEdgeRadius; // document px
uniform float uGranulation;
uniform float uTooth;      // dry media catch on the paper peaks
uniform float uToothFine;  // 0 paper structure .. 1 pixel-fine pigment grain
uniform float uBurnish;    // waxy pigment: heavy layers fill the paper tooth completely
uniform sampler2D uFine;
uniform float uFineScale;  // document px per fine-grain tile
uniform float uPigmentVar;
uniform sampler2D uPaper;
uniform float uPaperScale; // document px per paper tile
uniform sampler2D uClouds;
uniform float uCloudScale;
uniform vec2 uNoiseOffset;
uniform int uUseSel;       // paint only inside the selection
uniform sampler2D uSel;

float covAt(vec2 doc) {
    vec2 uv = doc / uDocSize;
    float c = texture(uStroke, uv).r;
    if (uUsePred == 1) c = max(c, texture(uPred, uv).r);
    return c;
}

float gRim = 0.0; // set by strokeAlpha: how much of the dried rim this pixel is

float strokeAlpha(vec2 doc) {
    gRim = 0.0;
    float cov = covAt(doc);
    float a = cov;
    if (uWetEdges > 0.0) {
        // neighbourhood: local plateau (max) and how much of it is covered (mean)
        float sum = 0.0;
        float mx = cov;
        for (int i = 0; i < 8; i++) {
            float ang = float(i) * 0.7853982 + 0.3926991;
            vec2 dir = vec2(cos(ang), sin(ang));
            float c1 = covAt(doc + dir * uEdgeRadius);
            float c2 = covAt(doc + dir * (uEdgeRadius * 0.45));
            sum += c1 + c2;
            mx = max(mx, max(c1, c2));
        }
        if (mx <= 0.001) return 0.0;
        float mean = sum / 16.0;
        float rel = cov / mx;
        float n = texture(uClouds, (doc + uNoiseOffset) / uCloudScale).r;
        // the soft falloff dries into a crisp, slightly ragged boundary
        float hp = texture(uPaper, doc / uPaperScale).r;
        float t = 0.42 + uWetEdges * (0.3 * (n - 0.5) + 0.22 * (hp - 0.5));
        float mask = smoothstep(t - 0.07, t + 0.07, rel);
        // pigment flows outwards and dries darker at the rim
        float rim = smoothstep(0.08, 0.5, 1.0 - mean / mx);
        gRim = rim * mask;
        a = mx * mask * (1.0 - 0.35 * uWetEdges + 0.95 * uWetEdges * rim);
    }
    if (a <= 0.0) return 0.0;
    if (uTooth > 0.0) {
        // light touch: only the peaks take pigment; more pressure / more layers fill the valleys
        float hp = texture(uPaper, doc / uPaperScale).r;
        if (uToothFine > 0.0) hp = mix(hp, texture(uFine, doc / uFineScale).r, uToothFine);
        float depth = a * (2.6 - 1.4 * uTooth);
        float soft = 0.12 - 0.06 * uToothFine;
        float m = smoothstep(1.0 - depth - soft, 1.0 - depth + soft, hp);
        float dry = m * (0.6 + 0.5 * hp);
        dry = mix(dry, 1.0, 0.85 * uBurnish * smoothstep(0.55, 0.95, a));
        a *= mix(1.0, dry, uTooth);
    }
    if (uPigmentVar > 0.0) {
        float n2 = texture(uClouds, (doc * 0.7 + uNoiseOffset.yx) / uCloudScale).r;
        a *= mix(1.0, 0.45 + 1.1 * n2, uPigmentVar);
    }
    if (uGranulation > 0.0) {
        float h = texture(uPaper, doc / uPaperScale).r;
        a *= mix(1.0, 0.55 + 0.9 * (1.0 - h), uGranulation);
    }
    return clamp(a, 0.0, 1.0);
}

vec4 applyStroke(vec4 s, vec2 doc) {
    float k = clamp(strokeAlpha(doc) * uStrokeColor.a, 0.0, 1.0);
    if (uUseSel == 1) k *= texture(uSel, doc / uDocSize).r;
    if (k <= 0.0) return s;
    if (uStrokeMode == 2) return s * (1.0 - k);
    vec3 sc = uStrokeColor.rgb;
    if (uColorDyn == 1) {
        vec4 cb = texture(uColorBuf, doc / uDocSize);
        if (cb.a > 0.002) sc = cb.rgb / cb.a;
    }
    // dried watercolor edge: darker and a little less saturated
    if (gRim > 0.0) {
        float g = dot(sc, vec3(0.299, 0.587, 0.114));
        sc = mix(sc, vec3(g), 0.25 * uWetEdges * gRim) * (1.0 - 0.3 * uWetEdges * gRim);
    }
    vec3 lc = s.a > 0.0 ? s.rgb / s.a : vec3(1.0);
    if (uAlphaLock == 1) {
        vec3 nc = uMultiply == 1 ? lc * sc : uMultiply == 2 ? pigmentMix(lc, sc, 0.7) : sc;
        s.rgb = s.a * mix(lc, nc, k);
        return s;
    }
    if (uMultiply == 1) {
        vec3 rgb = k * (1.0 - s.a) * sc + s.a * lc * (1.0 - k + k * sc);
        return vec4(rgb, k + s.a - k * s.a);
    }
    if (uMultiply == 2) {
        // waxy layers: the new color mixes with the one underneath like pigment
        return paintMix(s, vec4(sc, 1.0), k);
    }
    return vec4(sc * k, k) + s * (1.0 - k);
}
"""

    /** Composites one layer over the running result (uDst), merging the in-progress stroke into the current layer. */
    const val COMPOSITE_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uDst;
uniform sampler2D uLayer;
uniform float uOpacity;
uniform int uMode;
uniform int uClip;           // clipping mask: multiply by the base layer's alpha
uniform sampler2D uClipBase;
out vec4 o;
""" + PIGMENT_LIB + STROKE_LIB + """
float overlayCh(float s, float d) {
    return d <= 0.5 ? 2.0 * s * d : 1.0 - 2.0 * (1.0 - s) * (1.0 - d);
}

vec3 blendFn(vec3 cs, vec3 cd) {
    if (uMode == 1) return cs * cd;                          // multiply
    if (uMode == 2) return cs + cd - cs * cd;                // screen
    if (uMode == 3) return vec3(overlayCh(cs.r, cd.r), overlayCh(cs.g, cd.g), overlayCh(cs.b, cd.b));
    if (uMode == 4) return min(cs + cd, vec3(1.0));          // add
    return cs;
}

void main() {
    vec2 uv = vDoc / uDocSize;
    vec4 d = texture(uDst, uv);
    vec4 s = texture(uLayer, uv);
    if (uStrokeMode != 0) s = applyStroke(s, vDoc);
    if (uClip == 1) s *= texture(uClipBase, uv).a;
    s *= uOpacity;
    if (uMode == 0) {
        o = s + d * (1.0 - s.a);
        return;
    }
    vec3 cs = s.a > 0.0 ? s.rgb / s.a : vec3(0.0);
    vec3 cd = d.a > 0.0 ? d.rgb / d.a : vec3(0.0);
    vec3 b = blendFn(cs, cd);
    o = vec4((1.0 - d.a) * s.rgb + (1.0 - s.a) * d.rgb + s.a * d.a * b, s.a + d.a - s.a * d.a);
}
"""

    /** Draws the composite to the screen over a checkerboard (visible if transparent). */
    const val DISPLAY_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uTex;
uniform vec2 uDocSize;
uniform int uHasSel;        // draw the selection outline
uniform sampler2D uSel;
uniform vec2 uSelOffset;    // selection being moved (document px)
uniform float uAntPhase;
uniform int uSelStroke;     // painting a selection: 1 adding, 2 subtracting
uniform sampler2D uSelCov;
uniform sampler2D uSelPred;
out vec4 o;

bool selIn(vec2 p) {
    vec2 q = p - uSelOffset;
    if (q.x < 0.0 || q.y < 0.0 || q.x > uDocSize.x || q.y > uDocSize.y) return false;
    return textureLod(uSel, q / uDocSize, 0.0).r >= 0.5;
}

void main() {
    // Footprint of this screen pixel in document pixels (handles zoom and rotation).
    vec2 dx = dFdx(vDoc);
    vec2 dy = dFdy(vDoc);
    float texelsPerPixel = max(length(dx), length(dy));
    vec4 c;
    if (texelsPerPixel <= 1.05) {
        c = texture(uTex, vDoc / uDocSize);
    } else {
        // Zoomed out: box-filter the footprint so thin lines do not shimmer or break up.
        int n = int(min(ceil(texelsPerPixel), 4.0));
        float fn = float(n);
        c = vec4(0.0);
        for (int j = 0; j < 4; j++) {
            if (j >= n) break;
            for (int i = 0; i < 4; i++) {
                if (i >= n) break;
                vec2 off = dx * ((float(i) + 0.5) / fn - 0.5) + dy * ((float(j) + 0.5) / fn - 0.5);
                c += texture(uTex, (vDoc + off) / uDocSize);
            }
        }
        c /= fn * fn;
    }
    float k = mod(floor(vDoc.x / 24.0) + floor(vDoc.y / 24.0), 2.0);
    vec3 bg = mix(vec3(0.78), vec3(0.92), k);
    vec3 rgb = c.rgb + bg * (1.0 - c.a);
    if (uSelStroke != 0) {
        vec2 uv = vDoc / uDocSize;
        float cv = clamp(max(texture(uSelCov, uv).r, texture(uSelPred, uv).r), 0.0, 1.0);
        vec3 tint = uSelStroke == 1 ? vec3(0.25, 0.55, 1.0) : vec3(1.0, 0.3, 0.3);
        rgb = mix(rgb, tint, 0.5 * cv);
    }
    if (uHasSel == 1) {
        // marching ants: dashes along the 50 % contour, about 3 screen px wide
        vec2 ex = dx * 1.5;
        vec2 ey = dy * 1.5;
        bool inside = selIn(vDoc);
        if (selIn(vDoc + ex) != inside || selIn(vDoc - ex) != inside ||
            selIn(vDoc + ey) != inside || selIn(vDoc - ey) != inside) {
            float d = mod(floor((gl_FragCoord.x + gl_FragCoord.y) / 7.0 + uAntPhase), 2.0);
            rgb = vec3(d * 0.95 + 0.02);
        }
    }
    o = vec4(rgb, 1.0);
}
"""

    /** Bakes the finished stroke: reads a copy of the layer, writes the new layer pixels (no blending). */
    const val STROKE_BAKE_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uLayerCopy;
out vec4 o;
""" + PIGMENT_LIB + STROKE_LIB + """
void main() {
    o = applyStroke(texture(uLayerCopy, vDoc / uDocSize), vDoc);
}
"""

    /** Selection painting: the stroke coverage as an 8-bit value (read back into the selection mask). */
    const val SEL_BAKE_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uStroke;
uniform vec2 uDocSize;
uniform float uOpacity;
out vec4 o;
void main() {
    float c = clamp(texture(uStroke, vDoc / uDocSize).r * uOpacity, 0.0, 1.0);
    o = vec4(c, c, c, 1.0);
}
"""

    /** Transform: the floating content drawn on a deformed mesh (position = document px, uv into the content). */
    /** Reference image placed on the canvas (tracing template); vDoc = image px. */
    const val REF_FS = """#version 300 es
precision mediump float;
in vec2 vDoc;
uniform sampler2D uTex;
uniform vec2 uSize;
uniform float uOpacity;
uniform int uGray;
out vec4 o;
void main() {
    vec4 c = texture(uTex, vDoc / uSize);
    if (uGray == 1) c.rgb = vec3(dot(c.rgb, vec3(0.299, 0.587, 0.114)));
    o = c * uOpacity;
}
"""

    const val TRANSFORM_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
}
"""

    const val TRANSFORM_FS = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uSrc;
uniform int uMaskMode; // 1: the source is a selection mask (R8)
out vec4 o;
void main() {
    vec4 c = texture(uSrc, vUv);
    o = uMaskMode == 1 ? vec4(c.r) : c;
}
"""

    /** Instanced dab quads. */
    const val DAB_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec4 aDab;   // x, y, radius, alpha
layout(location = 2) in float aAngle;
layout(location = 3) in vec4 aColor; // r, g, b, wetness
layout(location = 4) in float aRound; // per-dab roundness factor (pen tilt)
const int RES_SIZE = 256;
uniform mat4 uMvp;
uniform float uRoundness;
uniform int uMixMode;     // 1: dab color comes from the paint reservoir (color mixing brushes)
uniform int uMixBase;     // reservoir texel of the first instance
uniform sampler2D uRes0;  // reservoir texels with even index
uniform sampler2D uRes1;  // reservoir texels with odd index
out vec2 vLocal;
out vec2 vDocPos;
out vec2 vCenter;
out float vAlpha;
out float vRadius;
out vec4 vColor;
void main() {
    vec2 c = aPos * 2.0 - 1.0;
    float r = aDab.z;
    vec2 radii = vec2(r, max(r * uRoundness * aRound, 0.5));
    vec2 ext = radii + 1.0;          // one extra pixel for anti-aliasing
    vLocal = c * ext / radii;
    vec2 q = c * ext;
    float ca = cos(aAngle);
    float sa = sin(aAngle);
    vec2 rc = vec2(q.x * ca - q.y * sa, q.x * sa + q.y * ca);
    vDocPos = aDab.xy + rc;
    vCenter = aDab.xy;
    vAlpha = aDab.w;
    vRadius = min(radii.x, radii.y);
    vColor = aColor;
    if (uMixMode == 1) {
        int idx = (uMixBase + gl_InstanceID) % RES_SIZE;
        vec3 rc = idx % 2 == 0 ? texelFetch(uRes0, ivec2(idx, 0), 0).rgb : texelFetch(uRes1, ivec2(idx, 0), 0).rgb;
        vColor = vec4(rc, 0.0);
    }
    gl_Position = uMvp * vec4(vDocPos, 0.0, 1.0);
}
"""

    const val DAB_FS = """#version 300 es
precision highp float;
in vec2 vLocal;
in vec2 vDocPos;
in vec2 vCenter;
in float vAlpha;
in float vRadius;
in vec4 vColor;
uniform float uHardness;
uniform int uShapeMode;   // 0 procedural round, 1 shape texture
uniform sampler2D uShape;
uniform int uGrainMode;   // 0 none, 1 texturized (fixed to canvas), 2 moving with the dab
uniform sampler2D uGrain;
uniform float uGrainScale; // document px per grain tile
uniform float uGrainDepth;
uniform int uGrainFollow;  // tile scales with the dab radius
uniform vec2 uGrainRot;    // cos, sin
uniform vec2 uGrainOffset; // document px
uniform float uBoost;      // saturation of shape x grain (dense Procreate spacing)
uniform int uOutMode;   // 0 coverage into R, 1 premultiplied uniform color, 2 premultiplied dab color, 3 smudge, 4 paint
uniform vec2 uDelta;    // smudge: offset to the previous dab (document px)
uniform vec2 uPull;     // wet mix: pick up paint from behind the dab (stroke direction, in radii)
uniform float uStreak;  // color mixing: the color underneath shows in the bristle grooves / soft edge
uniform float uStretch;    // paint: how much of the dragged paint goes into the mix
uniform float uDensityExp; // paint: distance since the previous dab in radii (flow per distance)
uniform float uTooth;      // paint: dry brush on the paper tooth
uniform float uToothFine;
uniform sampler2D uPaper;
uniform float uPaperScale;
uniform sampler2D uFine;
uniform float uFineScale;
uniform vec4 uColor;    // straight rgb, a = opacity (mode 1)
uniform sampler2D uLayer; // current layer (mode 2, wet mixing)
uniform vec2 uDocSize;
uniform int uUseSel;      // modes 3 / 4: only inside the selection
uniform sampler2D uSel;
out vec4 o;
""" + PIGMENT_LIB + """void main() {
    float f;
    if (uShapeMode == 0) {
        float d = length(vLocal);
        if (d >= 1.0) discard;
        float aa = min(1.0, 1.2 / vRadius);
        float w = max(1.0 - uHardness, aa);
        f = clamp((1.0 - d) / w, 0.0, 1.0);
        f = f * f * (3.0 - 2.0 * f);
    } else {
        if (abs(vLocal.x) >= 1.0 || abs(vLocal.y) >= 1.0) discard;
        f = texture(uShape, vLocal * 0.5 + 0.5).r;
    }
    float shapeRaw = f;
    if (uGrainMode != 0) {
        vec2 gp = uGrainMode == 1 ? vDocPos : (vDocPos - vCenter);
        gp = vec2(gp.x * uGrainRot.x + gp.y * uGrainRot.y, -gp.x * uGrainRot.y + gp.y * uGrainRot.x) + uGrainOffset;
        float scale = uGrainFollow == 1 ? uGrainScale * vRadius / 50.0 : uGrainScale;
        float g = texture(uGrain, gp / max(scale, 1.0)).r;
        f *= mix(1.0, g, uGrainDepth);
    }
    if (uBoost > 1.001) f = 1.0 - pow(max(1.0 - f, 0.0), uBoost);
    float c = f * vAlpha;
    if (c <= 0.0) discard;
    if (uOutMode == 0) {
        o = vec4(c, 0.0, 0.0, c);
    } else if (uOutMode == 1) {
        float a = c * uColor.a;
        o = vec4(uColor.rgb * a, a);
    } else if (uOutMode == 4) {
        // paint (color mixing): straight onto the layer; mixes the reservoir color with the
        // paint dragged from the previous dab position, in proportion to the distance covered
        vec4 here = texture(uLayer, vDocPos / uDocSize);
        vec4 src = texture(uLayer, (vDocPos - uDelta) / uDocSize);
        float drag = clamp((uStretch + uStreak * (1.0 - shapeRaw)) * src.a, 0.0, 1.0);
        vec4 mixed = paintMix(vec4(vColor.rgb, 1.0), src, drag);
        float k0 = clamp(c * uColor.a, 0.0, 0.995);
        if (uTooth > 0.0) {
            float hp = texture(uPaper, vDocPos / uPaperScale).r;
            if (uToothFine > 0.0) hp = mix(hp, texture(uFine, vDocPos / uFineScale).r, uToothFine);
            float depth = c * (2.6 - 1.4 * uTooth);
            float soft = 0.12 - 0.06 * uToothFine;
            k0 *= mix(1.0, smoothstep(1.0 - depth - soft, 1.0 - depth + soft, hp), uTooth);
        }
        float k = 1.0 - pow(1.0 - k0, uDensityExp);
        if (uUseSel == 1) k *= texture(uSel, vDocPos / uDocSize).r;
        o = paintMix(here, mixed, k);
    } else if (uOutMode == 3) {
        // smudge: drag the paint from the previous dab position (uLayer = copy of the layer)
        vec4 here = texture(uLayer, vDocPos / uDocSize);
        // a blending stump also softens: average a small neighbourhood of the dragged paint
        vec2 sp = vDocPos - uDelta;
        float br = vRadius * 0.12;
        vec4 src = (texture(uLayer, sp / uDocSize) * 2.0
            + texture(uLayer, (sp + vec2(br, 0.0)) / uDocSize) + texture(uLayer, (sp - vec2(br, 0.0)) / uDocSize)
            + texture(uLayer, (sp + vec2(0.0, br)) / uDocSize) + texture(uLayer, (sp - vec2(0.0, br)) / uDocSize)) / 6.0;
        float ks = clamp(c * uColor.a, 0.0, 1.0);
        if (uUseSel == 1) ks *= texture(uSel, vDocPos / uDocSize).r;
        o = paintMix(here, src, ks);
    } else {
        vec3 col = vColor.rgb;
        if (vColor.a > 0.0) {
            vec4 l = texture(uLayer, (vDocPos - uPull * vRadius) / uDocSize);
            if (l.a > 0.002) col = mix(col, l.rgb / l.a, vColor.a * l.a);
        }
        if (uStreak > 0.0) {
            vec4 l = texture(uLayer, vDocPos / uDocSize);
            if (l.a > 0.002) col = mix(col, l.rgb / l.a, clamp(uStreak * (1.0 - shapeRaw) * l.a, 0.0, 1.0));
        }
        o = vec4(col * c, c);
    }
}
"""

    /**
     * Paint reservoir of color mixing brushes, one texel per dab: the brush picks up the
     * color at the leading edge of the dab and is refilled with fresh paint. Rendered one
     * texel at a time, reading the previous texel.
     */
    const val MIX_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uLayerSrc;
uniform sampler2D uRes;
uniform int uPrev;        // previous reservoir texel, -1 = fresh paint
uniform vec3 uPaint;      // straight paint color
uniform vec2 uDocSize;
uniform vec2 uSample;     // document px
uniform float uSampleR;
uniform float uPick;
uniform float uReload;
out vec4 o;
""" + PIGMENT_LIB + """void main() {
    vec3 r = uPrev < 0 ? uPaint : texelFetch(uRes, ivec2(uPrev, 0), 0).rgb;
    vec4 acc = vec4(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 p = uSample + vec2(float(i), float(j)) * uSampleR * 0.6;
            acc += texture(uLayerSrc, p / uDocSize);
        }
    }
    acc /= 9.0;
    if (acc.a > 0.002) r = pigmentMix(r, acc.rgb / acc.a, uPick * acc.a);
    r = pigmentMix(r, uPaint, uReload);
    o = vec4(r, 1.0);
}
"""
}
