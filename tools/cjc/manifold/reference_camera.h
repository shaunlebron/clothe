#include "_cjc/Channel.h"
typedef void (*SetAlpha)(Object,float);
typedef float (*GetAlpha)(Object);
typedef unsigned char *FieldBytes;
#define ObjectAt(p,n) ((Object*)((char*)(p)+(n)))
#include "_cjc/Hud.h"
#undef ObjectAt
extern Object Player(Object);
extern Position BodyUp(Object,Object);
extern float TimeScale(Object);
extern void SetTimeScale(float,Object);
__declspec(dllimport) int ReadFile(Object,void *,unsigned,unsigned *,Object);
__declspec(dllimport) unsigned SetFilePointer(Object,int,void *,unsigned);

static Object channel,setting,layers[3],tags[3],before[3],identity;
static unsigned slot;
extern Object Lut(Object,Object);
extern void Aniso(Object,int,Object);
extern void Wrap(Object,int,Object);
extern int LoadPixels(Object,void *,int,Object);
extern void ApplyPixels(Object,int,int,Object);

// The level's 32³ color lookup belongs after the screen gradients. Use a
// neutral lookup during capture and sample the original in the compositor.
Object FaceLut(Object data,Object method) {
    if(!size && !(marker && secondary)) return Lut(data,method);
    if(!identity) {
        static unsigned char rgb[32*32*32*4];
        if(!rgb[3]) for(int i=0;i<32768;i++) {
            rgb[4*i]=((i%32)*255+15)/31;
            rgb[4*i+1]=((i/1024)*255+15)/31;
            rgb[4*i+2]=((i/32%32)*255+15)/31;
            rgb[4*i+3]=255;
        }
        identity=Allocate(*(Object*)Black(0));
        MakeTexture(identity,1024,32,4,0,0);
        Wrap(identity,1,0);
        // Filtering across adjacent blue slices produces red outlines.
        Aniso(identity,0,0);
        LoadPixels(identity,rgb,sizeof rgb,0);
        ApplyPixels(identity,0,1,0);
    }
    return identity;
}

static float vignetteStrength;
extern void GlobalFloat(Object,int,float,Object);
void RememberVignette(Object cmd,int key,float value,Object method) {
    vignetteStrength=value;
    GlobalFloat(cmd,key,value,method);
}
extern Object Gradient(Object,Object);
Object RememberGrade(Object data,Object method) {
    setting=data;
    return Gradient(data,method);
}

// MobiusPostSetting contains two blended screen gradients. Keep them in
// screen space, independent of the orientation of the six world views.
static void captureGrade(Object cmd) {
    if(!setting || layers[0]) return;
    float *values=setting;
    Grade g={values[0x24/4],vignetteStrength,values[0x6c/4],values[0x70/4]};
    unsigned bytes;
    SetFilePointer(channel,GradeOffset+slot*sizeof g,0,0);
    WriteFile(channel,&g,sizeof g,&bytes,0);
    for(int i=0;i<3;i++) {
        Object texture=i==2 ? Lut(setting,0) : *(Object *)((char *)setting+0x28+16*i);
        layers[i]=Temporary(i==2?1024:256,i==2?32:256,0,0,0,0);
        tags[i]=Temporary(TagWidth+slot,TagHeight+16+i,0,0,0,0);
        before[i]=Temporary(TagWidth+Slots+slot,TagHeight+16+i,0,0,0,0);
        copy(cmd,texture,before[i]);
        copy(cmd,texture,layers[i]);
        copy(cmd,layers[i],tags[i]);
    }
}

// Match the helper boundary so Clang emits local storage in the same order.
static inline void releaseGrade(void) {
    for(int i=0;i<3;i++) if(layers[i]) {
        Release(layers[i],0);
        Release(tags[i],0);
        Release(before[i],0);
        layers[i]=0;
    }
    if(identity) {Destroy(identity,0);identity=0;}
}

static int plan(Request *req,Reply *reply) {
    static unsigned serial;
    if(!channel) channel=CreateFileW(L"flex.dat",0xc0000000,3,0,3,0,0);
    req->serial=++serial;
    unsigned bytes;
    SetFilePointer(channel,0,0,0);
    if(!WriteFile(channel,req,sizeof *req,&bytes,0)) return 0;
    // A loading frame can delay AppKit beyond a single refresh. Keep
    // waiting through that interval without hanging on a stalled helper.
    float start=Realtime(0);
    do {
        SetFilePointer(channel,sizeof *req,0,0);
        if(!ReadFile(channel,reply,sizeof *reply,&bytes,0)) return 0;
        if(bytes==sizeof *reply && reply->serial==serial) return 1;
    } while(Realtime(0)-start<.1f);
    return 0;
}

static float pitchSine(Rotation q) {
    Object player=Player(0);
    if(!player) return 0;
    Position up=BodyUp(player,0);
    return forwardPitchSine(q,up);
}

static void freeze(int active) {
    static float saved;
    if(active && !saved) {
        saved=TimeScale(0);
        if(saved) SetTimeScale(0,0);
    } else if(!active && saved) {
        if(TimeScale(0)==0) SetTimeScale(saved,0);
        saved=0;
    }
}

#if PLAY || GRAVITY
static int flexActive;
#include "_cjc/Aim.h"
#endif

#if GRAVITY
#include "Gravity.h"
#elif PORTAL || WRAP
#include "Route.h"
#endif

static void panorama(Object post,Object context,Object method,Object camera,int frame) {
    Object transform=Transform(camera,0);
    Rotation q;
    GetRotation(transform,&q,0);
#if WRAP
    Rotation original=q;
    q=outdoorAim(q,frame);
#endif
    float aspect=Aspect(camera,0),vfov=FieldOfView(camera,0);
    int w=Width(camera,0),h=Height(camera,0);
    Request req={0,w,h,vfov,pitchSine(q),GameTime(0),paused()};
    Reply reply;
#if LIVE
    req.serial=frame;
    reply=(Reply){frame,63,513,0,0,0};
#else
#if PLAY || GRAVITY
    flexActive=0;
#endif
    if(!plan(&req,&reply)) {
        hud(1);
        DoRender(post,context,method);
        return;
    }
#if PLAY || GRAVITY
    // A fading guide can request a stock detail pass without Flex.
    flexActive=reply.mask!=0;
    View original;
    int restore=trackAim(transform,&original);
    if(restore) GetRotation(transform,&q,0);
#endif
    slot=req.serial%Slots;
    if(!req.paused) freeze(reply.freeze);
    hud(req.paused ? 1 : reply.hud);
#endif
    int mask=reply.mask|(reply.detail?64:0);
    if(!mask) {
        DoRender(post,context,method);
        return;
    }
    Object faces[7],labels[7],starts[7];
    extra=1;
    for(int face=0;face<=6;face++) {
        if(!(mask&(1<<face))) continue;
#if PORTAL || WRAP
        view=face;
#endif
        size=face==6 ? 0 : reply.side;
        SetAspect(camera,size?1:aspect,0);
        Rotation pose=turn(q,face);
        SetRotation(transform,&pose,0);
        output=faces[face]=Temporary(size?size:w,size?size:h,0,0,0,0);
        int last=!(mask>>(face+1));
        prefix=starts[face]=Temporary(TagWidth+Slots+req.serial%Slots,TagHeight+face,0,0,0,0);
        marker=labels[face]=Temporary(TagWidth+req.serial%Slots,TagHeight+face+(last?8:0),0,0,0,0);
        if(last) projected=Temporary(w,h,0,0,0,0);
        DoRender(post,context,method);
        secondary=1;
    }
#if WRAP
    SetRotation(transform,&original,0);
#else
    SetRotation(transform,&q,0);
#endif
    SetAspect(camera,aspect,0);
    SetFov(camera,vfov,0);
    for(int i=0;i<7;i++) {
        if(!(mask&(1<<i))) continue;
#if LIVE
        if(frame==12) {output=faces[i];readback(513,513);}
        else
#endif
        Release(faces[i],0);
        Release(labels[i],0);
        Release(starts[i],0);
    }
#if GRAVITY
    recordGravity(transform,q,w,h);
#elif PORTAL || WRAP
    recordRoute(transform,q,w,h,req.serial,reply.snapshot);
#elif LIVE
    if(frame==12 || frame==1) {
        output=projected;
        readback(w,h);
        if(frame==12) { CloseHandle(logFile); finished=1; }
    } else
#elif SWEEP
    if(reply.snapshot) {
        output=projected;
        readback(w,h);
        if(reply.snapshot<0) {CloseHandle(logFile); finished=1;}
    } else
#endif
#if !GRAVITY && !PORTAL && !WRAP
    Release(projected,0);
#endif
    releaseGrade();
#if PLAY || GRAVITY
    if(restore) {
        SetPosition(transform,&original.eye,0);
        SetRotation(transform,&original.pose,0);
    }
#endif
    output=projected=marker=prefix=0;
    secondary=extra=size=0;
}
