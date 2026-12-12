#version 330
#extension GL_ARB_separate_shader_objects : require

// Unit meshes are baked by the original CPU emitter, not approximated here.
struct Plant { vec4 root; vec4 bend; vec4 shape; uvec4 stem; uvec4 flower; };
layout(std140) uniform LilyMesh { vec4 vertices[285]; };
layout(std140) uniform LilyField { mat4 VP; Plant field[192]; };
layout(location=0) out vec4 vertexColor;
void main() {
    int index=gl_InstanceIndex;
    int lod=int(field[index].shape.w);
    int size=lod==0?168:(lod==1?87:30);
    if(gl_VertexIndex>=size) {
        gl_Position=vec4(2.0,2.0,2.0,1.0); vertexColor=vec4(0.0);return;
    }
    vec4 a=vertices[gl_VertexIndex+(lod==0 ? 0:(lod==1?168:255))];
    int id=int(a.w);
    vec4 root=field[index].root, bend=field[index].bend, shape=field[index].shape;
    // Exact two-segment crossed stem profile and the 157 crown pivot.
    float mass=id==0?0.0:(id==1?.34:1.0);
    float radial=id==0?bend.z:(id==1?.5*(bend.z+bend.w):(id==2?bend.w:shape.x));
    vec2 v=mat2(shape.y,shape.z,-shape.z,shape.y)*a.xz;
    vec3 world=root.xyz;
    world.xz+=bend.xy*mass+radial*v;
    world.y+=id<3 ? a.y*root.w : (root.w+(a.y-1.0)*shape.x);
    gl_Position=VP*vec4(world,1.0);
    uint argb=id<4?field[index].stem[id&3]:field[index].flower[id&3];
    vertexColor=vec4((argb>>16)&255u,(argb>>8)&255u,argb&255u,argb>>24)/255.0;
}
