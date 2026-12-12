#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform FlowFogData {
    mat4 VP; mat4 InvVP;
    vec4 CenterRange; vec4 Tint; vec4 ZConv;
    vec4 Bounds[64]; vec4 Cells[256];
};
layout(location=0) out vec2 uv;
layout(location=1) flat out vec4 centerWeight;
layout(location=2) flat out vec3 invRadius;
layout(location=3) flat out vec3 boxMin;
layout(location=4) flat out vec3 boxMax;

void main() {
    centerWeight = Cells[2*gl_InstanceIndex];
    vec3 r = Cells[2*gl_InstanceIndex+1].xyz;
    invRadius = 1.0/r;
    int bounds = 2*int(Cells[2*gl_InstanceIndex+1].w);
    boxMin = Bounds[bounds].xyz;
    boxMax = Bounds[bounds+1].xyz;
    // Screen bounds are only a work limiter. A near-plane crossing expands the bounds;
    // it never clips an ellipsoid or changes the coordinates used to integrate density.
    vec4 p = VP * vec4(centerWeight.xyz,1.0);
    vec4 extent = abs(VP[0])*r.x + abs(VP[1])*r.y + abs(VP[2])*r.z;
    vec2 lo = vec2(-1.0), hi = vec2(1.0);
    if (p.w > extent.w + .001) {
        vec2 a = p.xy - extent.xy, b = p.xy + extent.xy;
        lo = max(lo, min(a/(p.w-extent.w),a/(p.w+extent.w)));
        hi = min(hi, max(b/(p.w-extent.w),b/(p.w+extent.w)));
    }
    int i = gl_VertexIndex;
    vec2 ndc = vec2((i==1 || i==2 || i==4) ? hi.x : lo.x,
                    (i==2 || i==4 || i==5) ? hi.y : lo.y);
    uv = .5*ndc+.5;
    gl_Position = vec4(ndc,0.0,1.0);
}
