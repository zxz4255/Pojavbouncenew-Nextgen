#version 330
#extension GL_ARB_separate_shader_objects : require

// 26.3: render after the world and before the HUD. O = camera at (0,0,0).
// The surface normal determines the mirror plane. There is no player-space UV mapping.
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 outColor;
uniform sampler2D SceneSampler;
uniform sampler2D DepthSampler;
uniform sampler2D Cells;
uniform sampler2D Materials;
uniform sampler2D Atlas;
uniform sampler2D Lyrics;
uniform sampler2D Skin0;
uniform sampler2D Skin1;
uniform sampler2D Skin2;
uniform sampler2D Skin3;
layout(std140) uniform RainReflectionData {
    mat4 VP; mat4 InvVP;
    vec4 Eye;       // camera within the current world-aligned section window, trace limit
    vec4 Ring;      // section wrap offsets, game time
    vec4 Sky;       // zenith, cool tint
    vec4 Haze;      // horizon, optional wave amplitude
    vec4 Strength;  // land, water, grazing, gain
    vec4 Depth;     // hardware depth -> clip depth, reversed z, blur in pixels
    vec4 Options;   // include sides/ceilings, actor count, lyric count, restrict exposure
    vec4 View;      // 1/screen, pure reflection flag
    vec4 Actors[12];
    vec4 Phrases[40];
    vec4 Glyphs[384];
};
const float EPS = 0.0017;
float max3(vec3 v) { return max(v.x,max(v.y,v.z)); }
float min3(vec3 v) { return min(v.x,min(v.y,v.z)); }
vec3 safe(vec3 d) { return mix(-max(abs(d),vec3(1e-6)),max(abs(d),vec3(1e-6)),greaterThanEqual(d,vec3(0.0))); }
bool skyPixel(float z) { return Depth.z>.5 ? z<1e-7 : z>.9999999; }
vec3 unproject(vec2 uv, float z) {
    vec4 h = InvVP*vec4(uv*2.0-1.0,z*Depth.x+Depth.y,1.0);
    return h.xyz/max(h.w,1e-7);
}
vec3 neighbor(vec2 uv) { return unproject(uv,textureLod(DepthSampler,uv,0.0).r); }
vec3 axisOf(vec3 n) {
    vec3 q = abs(n);
    if (q.x>=max(q.y,q.z)) return vec3(sign(n.x),0.0,0.0);
    if (q.y>=q.z) return vec3(0.0,sign(n.y),0.0);
    return vec3(0.0,0.0,sign(n.z));
}
// Use the shorter side of the cross at discontinuities rather than crossing a silhouette.
vec3 normalAt(vec3 p) {
    vec3 a = neighbor(texCoord+vec2(View.x,0.0))-p, b = p-neighbor(texCoord-vec2(View.x,0.0));
    vec3 c = neighbor(texCoord+vec2(0.0,View.y))-p, d = p-neighbor(texCoord-vec2(0.0,View.y));
    vec3 n = cross(dot(a,a)<dot(b,b) ? a:b, dot(c,c)<dot(d,d) ? c:d);
    n *= inversesqrt(max(dot(n,n),1e-22));
    if (dot(n,p)>0.0) n = -n;
    return max3(abs(n))>.998 ? axisOf(n) : n;
}
bool inside(ivec3 p) { return all(greaterThanEqual(p,ivec3(0))) && all(lessThan(p,ivec3(128,96,128))); }
ivec2 tile(ivec3 p) {
    ivec3 s = ((p >> 4)+ivec3(Ring.xyz)) % ivec3(8,6,8);
    return ivec2(s.x,s.z+s.y*8);
}
ivec4 cellAt(ivec3 p) {
    ivec3 c = p & ivec3(15);
    ivec2 where = tile(p)*ivec2(256,16)+ivec2(c.x+c.z*16,c.y);
    return ivec4(texelFetch(Cells,where,0)*255.0+.5);
}
bool emptyBrick(ivec3 p) {
    ivec3 c = (p >> 2) & ivec3(3);
    ivec2 where = tile(p)*ivec2(16,4)+ivec2(c.x+c.z*4,768+c.y);
    return texelFetch(Cells,where,0).r<.5;
}
vec4 table(int id,int n) { return texelFetch(Materials,ivec2((id&63)*16+n,id>>6),0); }
vec2 unpackUV(vec4 v) { return (v.xz+v.yw*256.0)*(255.0/65535.0); }
int faceOf(vec3 n) {
    return abs(n.x)>.5 ? (n.x>0.0 ? 5:4) : (abs(n.y)>.5 ? (n.y>0.0 ? 1:0) : (n.z>0.0 ? 3:2));
}
vec2 faceUV(vec3 uv, vec3 n) {
    if (abs(n.x)>.5) return vec2(n.x>0.0 ? 1.0-uv.z:uv.z,1.0-uv.y);
    if (abs(n.y)>.5) return vec2(uv.x,n.y>0.0 ? uv.z:1.0-uv.z);
    return vec2(n.z>0.0 ? uv.x:1.0-uv.x,1.0-uv.y);
}
vec3 environment(vec3 dir) {
    float h = smoothstep(-.12,.94,dir.y);
    return mix(Haze.rgb,Sky.rgb,h) * mix(.49,1.0,smoothstep(-.65,.13,dir.y));
}
// Reproject a *known* hit only. Off-screen and occluded hits use the face atlas instead of
// clamping or rescaling the scene, so the image never sticks to the top edge of the screen.
bool visibleColor(vec3 point, float tolerance, out vec3 color) {
    vec4 clip = VP*vec4(point,1.0);
    if (clip.w<=.01) return false;
    vec2 uv = clip.xy/clip.w*.5+.5;
    vec2 border = View.xy*(Depth.w+1.0);
    if (any(lessThan(uv,border)) || any(greaterThan(uv,1.0-border))) return false;
    vec3 test = neighbor(uv)-point;
    if (dot(test,test)>tolerance*tolerance) return false;
    color = textureLod(SceneSampler,uv,0.0).rgb;
    if (Depth.w>.01) {
        vec2 h=View.xy*Depth.w;
        color=color*.44+.14*(textureLod(SceneSampler,uv+h,0.0).rgb+textureLod(SceneSampler,uv-h,0.0).rgb+
                              textureLod(SceneSampler,uv+vec2(h.x,-h.y),0.0).rgb+textureLod(SceneSampler,uv+vec2(-h.x,h.y),0.0).rgb);
    }
    return true;
}
// Entry distance for one local box; use the exit when the origin is inside it.
float boxHit(vec3 ro, vec3 inv, vec3 low, vec3 high, out vec3 norm) {
    vec3 a=(low-ro)*inv, b=(high-ro)*inv;
    vec3 enter=min(a,b), leave=max(a,b);
    float t=max3(enter), e=min3(leave);
    if (t>e || e<=EPS) return 1e5;
    vec3 side = t>EPS ? enter : -leave;
    norm = side.x>=max(side.y,side.z) ? vec3(1,0,0) : (side.y>=side.z ? vec3(0,1,0):vec3(0,0,1));
    norm *= sign(inv)*(t>EPS?-1.0:1.0);
    return t>EPS?t:e;
}
// Hierarchical boundary traversal. Each transition lands in the next voxel or empty 4^3 brick.
// Positions are always evaluated from the original line equation, never from a screen-space step.
vec3 worldHit(vec3 ro, vec3 dir, inout float best) {
    vec3 origin=ro+Eye.xyz;
    vec3 inv=1.0/safe(dir);
    vec3 posDir=step(vec3(0.0),dir);
    float t=0.0;
    ivec3 prev=ivec3(-2);
    bool skip=false;
    for (int stepNo=0;stepNo<170;stepNo++) {
        vec3 samplePos=origin+dir*(t+EPS);
        ivec3 v=ivec3(floor(samplePos));
        if (t>=best || !inside(v)) break;
        ivec3 brick=v>>2;
        if (any(notEqual(prev,brick))) { skip=emptyBrick(v); prev=brick; }
        if (!skip) {
            ivec4 cell=cellAt(v);
            int id=cell.x+256*cell.y;
            if (id!=0) {
                vec3 n;
                vec3 lo=vec3(v), hi=lo+1.0;
                if ((cell.w&4)!=0) { lo+=table(id,12).xyz; hi=vec3(v)+table(id,13).xyz; }
                float hit=boxHit(origin,inv,lo,hi,n);
                if (hit<best) {
                    vec3 p=origin+hit*dir;
                    int face=faceOf(n);
                    vec2 a=unpackUV(table(id,face*2)), b=unpackUV(table(id,face*2+1));
                    vec2 coord=faceUV(clamp(p-vec3(v),0.0,1.0),n);
                    vec4 material=textureLod(Atlas,mix(a,b,clamp(coord,.006,.994)),0.0);
                    if (material.a>.35) {
                        best=hit;
                        vec3 c;
                        if (visibleColor(p-Eye.xyz,.075+.002*hit,c)) return c;
                        vec4 tint=table(id,14);
                        if ((int(tint.w*255.0+.5)&(1<<face))!=0) material.rgb*=tint.rgb;
                        float light=clamp(dot(Sky.rgb,vec3(.25,.6,.15))+.18,.12,1.0);
                        float shade=.78+.20*n.y+.07*abs(n.z);
                        c=material.rgb*max(vec3(float(cell.z)/15.0),vec3(light*shade));
                        return mix(c,Haze.rgb,smoothstep(6.0,Eye.w*1.22,hit)*.68);
                    }
                }
            }
        }
        vec3 boundary=skip ? (vec3(brick)+posDir)*4.0 : vec3(v)+posDir;
        t=max(t+EPS,min3((boundary-origin)*inv));
    }
    return environment(dir);
}
vec2 turn(vec2 p,vec2 cs) { return vec2(cs.x*p.x+cs.y*p.y,-cs.y*p.x+cs.x*p.y); }
vec4 skin(int id,vec2 uv) {
    if(id==0) return textureLod(Skin0,uv,0.0);
    if(id==1) return textureLod(Skin1,uv,0.0);
    if(id==2) return textureLod(Skin2,uv,0.0);
    return textureLod(Skin3,uv,0.0);
}
// Same 64x64 skin layout for base and outer layers. Each component has its own pivot.
vec2 unwrapSkin(vec3 f,vec3 n,vec3 dim) {
    vec2 u=faceUV(f,n);
    if(n.y>.5) return vec2(dim.z,0.0)+dim.xz*u;
    if(n.y<-.5) return vec2(dim.z+dim.x,0.0)+dim.xz*u;
    if(n.x>.5) return vec2(dim.z+dim.x,dim.z)+dim.zy*u;
    if(n.x<-.5) return vec2(0.0,dim.z)+dim.zy*u;
    return vec2(n.z>.5 ? dim.z : dim.x+2.0*dim.z,dim.z)+dim.xy*u;
}
void playerHit(int id,vec3 ro,vec3 rd,inout float best,inout vec3 c) {
    vec4 feet=Actors[id*3], body=Actors[id*3+1], head=Actors[id*3+2];
    vec3 p=ro-feet.xyz, v=rd;
    vec3 broadNormal;
    if (boxHit(p,1.0/safe(v),vec3(-1.0,-.05,-1.0),vec3(1.0,feet.w+.08,1.0),broadNormal)>=best) return;
    p.xz=turn(p.xz,body.xy); v.xz=turn(v.xz,body.xy);
    float scale=feet.w/32.0;
    for(int i=0;i<6;i++) {
        vec3 o=p,d=v, size=vec3(4,12,4);
        vec2 uv=vec2(0,16), layer=vec2(0,32);
        if(i==0) {
            size=vec3(8); uv=vec2(0); layer=vec2(32,0);
            o.y-=24.0*scale;
            o.xz=turn(o.xz,head.xy); d.xz=turn(d.xz,head.xy);
            vec2 ang=vec2(cos(head.z),sin(head.z));
            o.yz=turn(o.yz,ang);d.yz=turn(d.yz,ang);o.y-=4.0*scale;
        } else if(i==1) {
            size=vec3(8,12,4);uv=vec2(16,16);layer=vec2(16,32);o.y-=18.0*scale;
        } else {
            float s=(i==2 || i==4)?1.0:-1.0;
            bool arm=i<4;
            o.x-=s*(arm?6.0:2.0)*scale;
            o.y-=(arm?23.0:12.0)*scale;
            float a=s*(arm?-.8:1.0)*body.z;
            if(i==2) a-=1.15*sin(3.14159*head.w);
            vec2 ang=vec2(cos(a),sin(a));
            o.yz=turn(o.yz,ang);d.yz=turn(d.yz,ang);o.y+=(arm?5.0:6.0)*scale;
            if(i==2) {uv=vec2(40,16);layer=vec2(40,32);}
            if(i==3) {uv=vec2(32,48);layer=vec2(48,48);}
            if(i==5) {uv=vec2(16,48);layer=vec2(0,48);}
        }
        vec3 halfSize=scale*size*.5, normal;
        float t=boxHit(o,1.0/safe(d),-halfSize,halfSize,normal);
        if(t>=best) continue;
        best=t;
        vec3 projected;
        if(body.w<.5 && visibleColor(ro+rd*t,.14,projected)) { c=projected; continue; }
        vec2 f=unwrapSkin(clamp((o+d*t)/(size*scale)+.5,.003,.997),normal,size);
        vec4 base=skin(id,(uv+f)/64.0), outer=skin(id,(layer+f)/64.0);
        c=mix(base.rgb,outer.rgb,outer.a)*(.78+normal.y*.16);
    }
}
vec3 rgb(int x) { return vec3((x>>16)&255,(x>>8)&255,x&255)/255.0; }
void lyricHit(int i,vec3 ro,vec3 dir,float best,inout vec3 color) {
    vec4 origin=Phrases[5*i], x=Phrases[5*i+1], y=Phrases[5*i+2], rect=Phrases[5*i+3];
    vec3 n=cross(x.xyz,y.xyz);
    float den=dot(n,dir);
    if(abs(den)<1e-6) return;
    float t=dot(origin.xyz-ro,n)/den;
    if(t<=0.0 || t>best) return;
    vec3 h=ro+t*dir-origin.xyz;
    vec2 p=vec2(dot(x.xyz,h),dot(y.xyz,h));
    if(any(lessThan(p,rect.xy))||any(greaterThan(p,rect.zw)))return;
    for(int k=int(origin.w); k<int(x.w); k++) {
        vec4 bounds=Glyphs[3*k];
        if(any(lessThan(p,bounds.xy))||any(greaterThan(p,bounds.zw)))continue;
        vec2 f=(p-bounds.xy)/(bounds.zw-bounds.xy);
        vec4 uv=Glyphs[3*k+1], info=Glyphs[3*k+2];
        vec2 st=mix(uv.xy,uv.zw,f);
        vec2 blur=(uv.zw-uv.xy)/max(bounds.zw-bounds.xy,vec2(1.0))*Depth.w*.7;
        float a=.52*textureLod(Lyrics,st,0.0).a + .24*(textureLod(Lyrics,st+blur,0.0).a+textureLod(Lyrics,st-blur,0.0).a);
        vec2 colors=Phrases[5*i+4].xy;
        bool lit=f.x<info.x;
        color=mix(color,rgb(int(lit ? colors.y:colors.x)),a*(lit?info.y:y.w));
    }
}
void main() {
    float depth=textureLod(DepthSampler,texCoord,0.0).r;
    if(skyPixel(depth))discard;
    vec3 p=unproject(texCoord,depth);
    vec3 n=normalAt(p);
    if(dot(n,n)<.9 || (Options.x<.5 && n.y<.95))discard;
    vec3 cellPoint=p+Eye.xyz-n*.006;
    ivec3 ip=ivec3(floor(cellPoint));
    bool water=false;
    if(inside(ip)) {
        ivec4 m=cellAt(ip);
        water=(m.w&1)!=0;
        if(!water && ((m.w&2)==0 || (m.x+m.y==0))) discard;
        // Do not turn an entity standing in front of the receiver into a wet surface.
        if(!water && (m.w&4)==0 && max3(abs(n))>.999 &&
           abs(dot(p+Eye.xyz-vec3(ip)-.5,n)-.5)>.022) discard;
    } else if (Options.w>.5 || max3(abs(n))<.997) discard;
    float base=water?Strength.y:Strength.x;
    if(base<=0.0001) discard;
    vec3 incident=normalize(p);
    float grazing=1.0-clamp(-dot(incident,n),0.0,1.0);
    float alpha=clamp((base+(1.0-base)*Strength.z*pow(grazing,5.0))*Strength.w,0.0,1.0);
    vec3 normal=n;
    if(Haze.w>0.0 && n.y>.9) {
        vec2 w=p.xz+Eye.xz+Ring.xz*16.0;
        vec2 uv=6.2831853*w/128.0;
        normal=normalize(n+vec3(sin(uv.x*53.0+Ring.w*2.3),0.0,cos(uv.y*67.0+Ring.w*1.7))*.014*Haze.w);
    }
    vec3 dir=reflect(incident,normal);
    vec3 ro=p+n*.006;
    float best=Eye.w;
    vec3 color=worldHit(ro,dir,best);
    for(int i=0; i<int(Options.y); i++) playerHit(i,ro,dir,best,color);
    for(int i=0; i<int(Options.z); i++) lyricHit(i,ro,dir,best,color);
    if(View.z<.5) color*=mix(vec3(1.0),vec3(.68,.79,1.0),Sky.w);
    outColor=vec4(color*alpha,alpha);
}
