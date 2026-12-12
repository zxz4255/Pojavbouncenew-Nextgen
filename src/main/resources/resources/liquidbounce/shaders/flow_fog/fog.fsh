#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform FlowFogData {
    mat4 VP; mat4 InvVP;
    vec4 CenterRange; vec4 Tint; vec4 ZConv;
    vec4 Bounds[64]; vec4 Cells[256];
};
uniform sampler2D DepthSampler;
layout(location=0) in vec2 uv;
layout(location=1) flat in vec4 centerWeight;
layout(location=2) flat in vec3 invRadius;
layout(location=3) flat in vec3 boxMin;
layout(location=4) flat in vec3 boxMax;
layout(location=0) out vec4 outColor;

// Integral of (q - x*x)^2. Compact support has zero value and derivative at the edge.
float integral(float x, float q) { return x*(q*q+x*x*(.2*x*x-2.0*q/3.0)); }
void main() {
    float z = textureLod(DepthSampler,uv,0.0).r*ZConv.x+ZConv.y;
    vec4 hit = InvVP * vec4(uv*2.0-1.0,z,1.0);
    float len = max(length(hit.xyz), 1e-6);
    vec3 rd = hit.xyz/len;
    float wall = len/max(1e-7, hit.w);
    vec3 ray = rd*invRadius;
    float speed = length(ray);
    vec3 axis = ray/speed, center = centerWeight.xyz*invRadius;
    float along = dot(center,axis);
    vec3 radial = center-axis*along;
    float q = 1.0-dot(radial,radial);
    if (q<=0.0) discard;
    // Hard world-space sphere, including third-person cameras outside it.
    float proj = dot(rd, CenterRange.xyz);
    float rr = proj*proj + CenterRange.w*CenterRange.w - dot(CenterRange.xyz,CenterRange.xyz);
    if (rr<=0.0) discard;
    float radius = sqrt(rr), edge = sqrt(q);
    vec3 inv=1.0/mix(-max(abs(rd),vec3(1e-7)),max(abs(rd),vec3(1e-7)),greaterThanEqual(rd,vec3(0.0)));
    vec3 t0=boxMin*inv, t1=boxMax*inv;
    vec3 first=min(t0,t1), last=max(t0,t1);
    float enter=max(first.x,max(first.y,first.z));
    float leave=min(last.x,min(last.y,last.z));
    float a = max(-edge,max(max(0.0,enter),proj-radius)*speed-along);
    float b = min( edge,min(min(wall,leave),proj+radius)*speed-along);
    if (b<=a) discard;
    float path = (integral(b,q)-integral(a,q))/speed;
    float alpha = 1.0-exp(-max(path,0.0)*centerWeight.w*Tint.a);
    outColor = vec4(Tint.rgb*alpha,alpha);
}
