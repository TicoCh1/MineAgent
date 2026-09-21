#version 150
uniform sampler2D Sampler0;
in vec2 texCoord;
in vec4 vertexColor;
out vec4 fragColor;
void main() {
    // Negative UV marks a solid cut surface. Cutout alpha remains geometric coverage.
    vec4 color = texCoord.x < 0.0 ? vertexColor : texture(Sampler0, texCoord) * vertexColor;
    if (color.a < 0.1) discard;
    fragColor = vec4(color.rgb, 1.0);
}
