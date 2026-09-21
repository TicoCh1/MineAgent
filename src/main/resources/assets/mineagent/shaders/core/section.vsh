#version 150
in vec3 Position;
in vec2 UV0;
in vec4 Color;
layout(std140) uniform CaptureTransform { mat4 Transform; };
out vec2 texCoord;
out vec4 vertexColor;
void main() {
    gl_Position = Transform * vec4(Position, 1.0);
    texCoord = UV0;
    vertexColor = Color;
}
