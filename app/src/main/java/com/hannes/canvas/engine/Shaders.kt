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

    /**
     * Composites one layer over the running result (uDst), optionally merging
     * the in-progress stroke into the layer first. All colors premultiplied.
     */
    const val COMPOSITE_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uDst;
uniform sampler2D uLayer;
uniform sampler2D uStroke;
uniform sampler2D uPred;
uniform vec2 uDocSize;
uniform float uOpacity;
uniform int uMode;
uniform int uStrokeMode;   // 0 none, 1 paint, 2 erase
uniform vec4 uStrokeColor; // rgb straight color, a = stroke opacity
uniform int uAlphaLock;
uniform sampler2D uColorBuf; // per-dab stroke color (premultiplied), if uColorDyn == 1
uniform int uColorDyn;
out vec4 o;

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
    if (uStrokeMode != 0) {
        // in-progress stroke plus the predicted tail (same coverage model, no double darkening)
        float cov = max(texture(uStroke, uv).r, texture(uPred, uv).r);
        float k = clamp(cov * uStrokeColor.a, 0.0, 1.0);
        vec3 sc = uStrokeColor.rgb;
        if (uColorDyn == 1) {
            vec4 cb = texture(uColorBuf, uv);
            if (cb.a > 0.002) sc = cb.rgb / cb.a;
        }
        if (uStrokeMode == 1) {
            if (uAlphaLock == 1) {
                s.rgb = sc * k * s.a + s.rgb * (1.0 - k);
            } else {
                s = vec4(sc * k, k) + s * (1.0 - k);
            }
        } else {
            s *= (1.0 - k);
        }
    }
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
out vec4 o;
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
    o = vec4(c.rgb + bg * (1.0 - c.a), 1.0);
}
"""

    /** Samples a coverage texture (stroke buffer) for baking into a layer. */
    const val STROKE_BAKE_FS = """#version 300 es
precision highp float;
in vec2 vDoc;
uniform sampler2D uStroke;
uniform vec2 uDocSize;
uniform vec4 uStrokeColor; // straight rgb, a = opacity
uniform sampler2D uColorBuf;
uniform int uColorDyn;
out vec4 o;
void main() {
    vec2 uv = vDoc / uDocSize;
    float k = clamp(texture(uStroke, uv).r * uStrokeColor.a, 0.0, 1.0);
    vec3 sc = uStrokeColor.rgb;
    if (uColorDyn == 1) {
        vec4 cb = texture(uColorBuf, uv);
        if (cb.a > 0.002) sc = cb.rgb / cb.a;
    }
    o = vec4(sc * k, k);
}
"""

    /** Instanced dab quads. */
    const val DAB_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec4 aDab;   // x, y, radius, alpha
layout(location = 2) in float aAngle;
layout(location = 3) in vec4 aColor; // r, g, b, wetness
uniform mat4 uMvp;
uniform float uRoundness;
out vec2 vLocal;
out vec2 vDocPos;
out vec2 vCenter;
out float vAlpha;
out float vRadius;
out vec4 vColor;
void main() {
    vec2 c = aPos * 2.0 - 1.0;
    float r = aDab.z;
    vec2 radii = vec2(r, max(r * uRoundness, 0.5));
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
uniform int uOutMode;   // 0 coverage into R, 1 premultiplied uniform color, 2 premultiplied dab color
uniform vec4 uColor;    // straight rgb, a = opacity (mode 1)
uniform sampler2D uLayer; // current layer (mode 2, wet mixing)
uniform vec2 uDocSize;
out vec4 o;
void main() {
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
    } else {
        vec3 col = vColor.rgb;
        if (vColor.a > 0.0) {
            vec4 l = texture(uLayer, vDocPos / uDocSize);
            if (l.a > 0.002) col = mix(col, l.rgb / l.a, vColor.a * l.a);
        }
        o = vec4(col * c, c);
    }
}
"""
}
