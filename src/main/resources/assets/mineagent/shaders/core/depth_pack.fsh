#version 150
#extension GL_ARB_shader_bit_encoding : require
uniform sampler2D DepthSampler;
out vec4 fragColor;
void main() {
    uint bits = floatBitsToUint(texelFetch(DepthSampler, ivec2(gl_FragCoord.xy), 0).r);
    fragColor = vec4(bits & 255u, (bits >> 8u) & 255u, (bits >> 16u) & 255u, (bits >> 24u) & 255u) / 255.0;
}
