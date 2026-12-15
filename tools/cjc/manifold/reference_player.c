// IL2CPP player, Steam build 9427366. All calls use the Win64 ABI.
typedef void *Object;
typedef struct { float x,y,z,w; } Rotation;
typedef struct { float x,y,z; } Position;
#include "_cjc/Face.h"
extern void DoRender(Object post, Object context, Object method);
extern int FrameCount(Object method);
extern float Realtime(Object method);
extern Object Transform(Object camera,Object method);
extern void GetRotation(Object transform, Rotation *q,Object method);
extern void SetRotation(Object transform, Rotation *q,Object method);
extern void GetPosition(Object transform, Position *v,Object method);
extern float FieldOfView(Object camera,Object method);
extern int Width(Object camera,Object method);
extern int Height(Object camera,Object method);
extern _Bool IsOrtho(Object camera,Object method);

__declspec(dllimport) Object CreateFileW(const unsigned short *,unsigned,unsigned,Object,unsigned,unsigned,Object);
__declspec(dllimport) int WriteFile(Object,const void *,unsigned,unsigned *,Object);
__declspec(dllimport) int CloseHandle(Object);

static Object logFile;
struct Record {
    int frame;
    float time;
    int w,h;
    float fov;
    Position eye;
    Rotation q;
    int ortho;
};


extern Object Temporary(int,int,int,int,int,Object);
extern void Release(Object,Object);
extern void Target(void *,Object,Object);
extern void Fullscreen(Object,void *,Object,int,Object);
extern void SetActive(Object,Object);
extern Object Black(Object);
extern Object Allocate(Object);
extern void MakeTexture(Object,int,int,int,int,Object);
typedef struct {float x,y,w,h;} Rect;
extern void ReadPixels(Object,Rect,int,int,int,Object);
extern Object GetPixels(Object,Object);
extern void Destroy(Object,Object);
extern float GameTime(Object);
extern float Delta(Object);
extern void Rain(Object,Object);
extern void Backing(Object,int *,int *,Object);
extern void SetFov(Object,float,Object);
extern float Aspect(Object,Object);
extern void SetAspect(Object,float,Object);
static int size,measuring;
static int extra, secondary;
static Object output;

// Hold the fog and post transition clocks and tick rain only on the stock pass.
float Step(Object method) {return secondary ? 0 : Delta(method);}
void TickRain(Object rain,Object method) {if (!secondary) Rain(rain,method);}

extern void Blit(Object,Object,void *,Object);
static Object prefix,marker,projected;
static void copy(Object cmd,Object source,Object dest) {
    unsigned long long target[5];
    Target(target,dest,0);
    Blit(cmd,source,target,0);
}

// A small blit tags the preceding color pass for the Metal compositor.
// Keep each texture alive until the final command has consumed all views.
static void tag(Object cmd,void *screen) {
    if(!marker) return;
    copy(cmd,output,marker);
    if(projected) {
        copy(cmd,output,projected);
        Blit(cmd,projected,screen,0);
    }
}

// Unity uses a blit for the normal path and a fullscreen material for the alternate path.
void Finish(Object cmd,void *screen,Object material,int pass,Object method) {
    if(output) {
        unsigned long long target[5];
        if(prefix) copy(cmd,Black(0),prefix);
        Target(target,output,0);
        Fullscreen(cmd,target,material,pass,method);
    }
    tag(cmd,screen);
    if(!extra) Fullscreen(cmd,screen,material,pass,method);
}

static void readback(int w,int h) {
    Object image=Allocate(*(Object*)Black(0));
    MakeTexture(image,w,h,4,0,0);
    SetActive(output,0);
    ReadPixels(image,(Rect){0,0,w,h},0,0,0,0);
    SetActive(0,0);
    Object pixels=GetPixels(image,0);
    unsigned wrote;
    WriteFile(logFile,(char*)pixels+32,w*h*16,&wrote,0);
    Destroy(image,0);
    Release(output,0);
    output=0;
}

extern _Bool Title(Object);
extern Object UI(Object);
extern void ContinueGame(Object,Object);
// SetupStartScreen has initialized the player and loaded the save index.
// Only replace the first title opening. Returning to the menu stays native.
extern Object Saves(Object);
extern int RecentSlot(Object,Object);
extern void OpenPanel(Object,_Bool,Object);
void OpenOrContinue(Object title,_Bool fade,Object method) {
    static int attempted;
    if(!attempted) {
        attempted=1;
        Object saves=Saves(0), ui=UI(0);
        Object panel=ui ? *(Object*)((char*)ui+0x60) : 0;
        if(panel && saves && RecentSlot(saves,0)>=0) {
            ContinueGame(panel,0);
            return;
        }
    }
    OpenPanel(title,fade,method);
}

// Only the studio splash coroutine's showSplashScreens read.
_Bool SkipSplash(int key,_Bool defaults,Object method) {return 0;}

// Only linked into the disposable check player.
static float pressed,continued;
static int finished;
extern void Quit(int,Object);
_Bool CheckPress(Object method) {
    (void)method;
    if(!pressed) pressed=Realtime(0);
    return 1;
}
_Bool CheckTitle(Object method) {
    int title=Title(method);
    if(finished) Quit(0,0);
    if(pressed && !continued && Realtime(0)>pressed+2) {
        Object panel=*(Object*)((char*)UI(0)+0x60);
        if(panel) {
            continued=Realtime(0);
            ContinueGame(panel,0);
        }
    }
    return title;
}

void Resolution(Object post,int *w,int *h,Object method) {
    if (size) *w=*h=size;
    else {
        Backing(post,w,h,method);
#if SWEEP
        // Record the actual world backing for stock and the first detail
        // pass. The final camera target alone cannot establish render scale.
        static int seen;
        int flag=marker ? 2 : 1;
        if(measuring && !(seen&flag)) {
            unsigned bytes;
            int dimensions[3]={flag,*w,*h};
            WriteFile(logFile,dimensions,sizeof dimensions,&bytes,0);
            seen|=flag;
        }
#endif
    }
}

void SetAngle(Object camera,float degrees,Object method) {
    SetFov(camera,captureAngle(size,degrees),method);
}

#if SAVE || RESUME
#include "Persistence.h"
#elif LIVE || PLAY || SWEEP || GRAVITY || PORTAL || WRAP || SESSION
#include "_cjc/Camera.h"
#endif

extern void WithPortals(Object,Object,Object);

// PortalView.RenderIntoCamera projects a scissor rectangle into the child
// RenderPassStack. Centimeters from a portal at large world coordinates,
// cancellation can cut whole columns off a view that fills the face.
// Let the native stencil alone bound these draws. Keep stock untouched.
void Nested(Object post,Object stack,Object method) {
#if PORTAL || WRAP
    portalMask|=1<<view;
    if(++depth>maxDepth) maxDepth=depth;
#endif
    if((size || (marker && secondary)) && *(float *)((char *)stack+0x3c)<.5f) {
        Rect *clip=(Rect *)((char *)stack+0x54);
        if(clip->w>.7f && clip->h>.7f) *clip=(Rect){0,0,1,1};
    }
    WithPortals(post,stack,method);
#if PORTAL || WRAP
    depth--;
#endif
}

void Render(Object post, Object context, Object method) {
    // MobiusPost.Camera is the source for both the wrap and portal stacks.
    Object camera=*(Object *)((char*)post+0x60);
    static int frames;
#if SAVE || RESUME
    if(continued && !Title(0) && !IsOrtho(camera,0) && ++frames>240) checkpoint(camera);
    DoRender(post,context,method);
    return;
#elif PLAY
    if(!Title(0) && !IsOrtho(camera,0)) panorama(post,context,method,camera,++frames);
    else {freeze(0); hud(1); DoRender(post,context,method);}
    return;
#elif SESSION
    if(!Title(0) && !IsOrtho(camera,0) && continued && ++frames>240) {
        panorama(post,context,method,camera,frames-240);
        if(!finished && (frames==825 || frames==915)) {
            Position eye;
            unsigned bytes;
            GetPosition(Transform(camera,0),&eye,0);
            WriteFile(logFile,&eye,sizeof eye,&bytes,0);
        }
        if(frames>=920 && !finished) {CloseHandle(logFile);finished=1;}
    } else DoRender(post,context,method);
    return;
#elif LIVE || SWEEP || GRAVITY || PORTAL || WRAP
    if(continued && !Title(0) && !IsOrtho(camera,0) && ++frames>240) {
#if OVERSIZED
        // Windowed Unity clamps to the desktop. Test larger world targets
        // offscreen without changing the display or taking focus.
        extern Object CameraTarget(Object,Object);
        extern void SetCameraTarget(Object,Object,Object);
        Object saved=CameraTarget(camera,0);
        Object target=Temporary(2304,1296,24,0,0,0);
        SetCameraTarget(camera,target,0);
#endif
        measuring=1;
        panorama(post,context,method,camera,frames-240);
#if OVERSIZED
        SetCameraTarget(camera,saved,0);
        Release(target,0);
#endif
    }
    else DoRender(post,context,method);
    return;
#endif
    if(!continued || Title(0) || IsOrtho(camera,0) || ++frames!=250) {
        DoRender(post,context,method);
        return;
    }
    Object transform=Transform(camera,0);
    Rotation q;
    GetRotation(transform,&q,0);
    // Rotate about local up, including when gravity has rotated the player.
    float aspect=Aspect(camera,0);
#if CUBE
    int count=8;
#else
    int count=3;
#endif
    for(int i=0;i<count;i++) {
        int face=i>0 && i<count-1 ? (count==3 ? 2 : i-1) : -1;
        Rotation pose=turn(q,face);
        size=face>=0 && count==8 ? 513 : 0;
        if(i) SetAspect(camera,size?1:aspect,0);
        struct Record r;
        r.w=size?size:Width(camera,0);
        r.h=size?size:Height(camera,0);
        output=Temporary(r.w,r.h,0,0,0,0);
        secondary=extra=i!=0;
        if(i) SetRotation(transform,&pose,0);
        DoRender(post,context,method);
        r.frame=FrameCount(0);
        r.time=GameTime(0);
        r.ortho=IsOrtho(camera,0);
        r.fov=FieldOfView(camera,0);
        GetPosition(transform,&r.eye,0);
        GetRotation(transform,&r.q,0);
        unsigned wrote;
        WriteFile(logFile,&r,sizeof r,&wrote,0);
        readback(r.w,r.h);
    }
    secondary=extra=0;
    CloseHandle(logFile);
    finished=1;
}

extern void InitSound(Object,Object);
extern void Background(int,Object);

void CheckStart(Object sound,Object method) {
    Background(1,0);
    logFile=CreateFileW(L"capture.bin",0x40000000,1,0,2,0,0);
    unsigned n;
    WriteFile(logFile,"init",4,&n,0);
    InitSound(sound,method);
}


void FinishBlit(Object cmd,Object source,void *screen,Object method) {
    if(output) {
        unsigned long long target[5];
        if(prefix) copy(cmd,Black(0),prefix);
        Target(target,output,0);
        Blit(cmd,source,target,method);
    }
    tag(cmd,screen);
    if(!extra) Blit(cmd,source,screen,method);
}

extern Object String(const char *);
extern int Property(Object,Object);
extern void GlobalFloat(Object,int,float,Object);

void ColorPass(Object cmd,void *target,Object material,int pass,Object method) {
    if(size || (marker && secondary)) {
#if PLAY || SWEEP || GRAVITY || PORTAL || WRAP || SESSION
        if(!secondary) captureGrade(cmd);
#endif
        static int overlay,vignette,chromatic;
        if(!overlay) {
            overlay=Property(String("_OverlayIntensity"),0);
            vignette=Property(String("_VignetteIntensity"),0);
            chromatic=Property(String("_ChromaticVignetteIntensity"),0);
        }
        GlobalFloat(cmd,overlay,0,0);
        GlobalFloat(cmd,vignette,0,0);
        GlobalFloat(cmd,chromatic,0,0);
    }
    Fullscreen(cmd,target,material,pass,method);
}
