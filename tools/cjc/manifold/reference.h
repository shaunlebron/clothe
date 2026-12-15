// Only player-initiated gravity changes pass through AimJump.
extern void JumpTo(Object,Position,Position,Object,Object);
extern _Bool Rotating(Object,Object);
extern Position Forward(Object,Object);
extern Position BodyForward(Object,Object);
extern Position BodyRight(Object,Object);
extern Position LocalAngles(Object,Object);
extern void SetAngles(Object,Position,Object);
extern void ForceLook(Object,float,Object);
extern float AimAtan(float,float,Object);
extern Rotation Slerp(Rotation,Rotation,float,Object);
extern Rotation LookRotation(Position,Position,Object);
extern Object StartTurn(Object,Object,Object);
extern float UnscaledDelta(Object);
extern void SetPosition(Object,Position *,Object);
extern _Bool Button(Object,Object);
extern _Bool ButtonDown(Object,Object);
#if GRAVITY
extern _Bool Jump(Object,Object);
#endif

static Object member(Object obj,int offset) {
    return *(Object*)((char*)obj+offset);
}

static float dot(Position a,Position b) {
    return a.x*b.x+a.y*b.y+a.z*b.z;
}

// For unit quaternions |dot| is cos(half the shortest rotation angle).
static float similarity(Rotation a,Rotation b) {
    float d=a.x*b.x+a.y*b.y+a.z*b.z+a.w*b.w;
    return d*d;
}

static Rotation compose(Rotation a,Rotation b) {
    return (Rotation){
        a.w*b.x+a.x*b.w+a.y*b.z-a.z*b.y,
        a.w*b.y-a.x*b.z+a.y*b.w+a.z*b.x,
        a.w*b.z+a.x*b.y-a.y*b.x+a.z*b.w,
        a.w*b.w-a.x*b.x-a.y*b.y-a.z*b.z};
}

typedef struct {Position eye; Rotation pose;} View;
static Object changing,wallTurn,extendedLook;
static float originalMin,originalMax;
static Position lastRay;
static Rotation tracked,finalView;
static int keepAim;
static struct {
    Object player;
    View offset;
    float start;
} spring;

// Instant can put a second wall in reach before the click is released.
// During the turn, accept a new press but don't repeat the landing press.
_Bool GravityHeld(Object key,Object method) {
#if GRAVITY
    _Bool held=Jump(key,method);
#else
    _Bool held=Button(key,method);
#endif
    if(!held || !flexActive || (!changing && !spring.player)) return held;
    return ButtonDown(key,method);
}

// Decay only the landing discontinuity. Walking and looking around apply
// in full on every frame, including the first one on the new floor.
static void applySpring(View *view,float time) {
    float x=24.f*(time-spring.start);
    if(x<0 || x>=12) {spring.player=0;return;}
    // Critically damped response (1+x) exp(-x). Approximate exp(-x)
    // by squaring exp(-x/256) eight times in the freestanding player.
    float u=x/256.f;
    float decay=1-u*(1-u*(.5f-u/6));
    for(int i=0;i<8;i++) decay*=decay;
    float weight=(1+x)*decay;
    Position e=spring.offset.eye;
    view->eye.x+=weight*e.x;
    view->eye.y+=weight*e.y;
    view->eye.z+=weight*e.z;
    Rotation delta=Slerp((Rotation){0,0,0,1},spring.offset.pose,weight,0);
    view->pose=compose(delta,view->pose);
}

static View departure;
void AimJump(Object player,Position wall,Position normal,Object forced,Object method) {
    if(!flexActive) {
        JumpTo(player,wall,normal,forced,method);
        return;
    }
    Object transform=Transform(member(player,0x38),0);
    GetPosition(transform,&departure.eye,0);
    GetRotation(transform,&departure.pose,0);
    tracked=departure.pose;
    if(spring.player==player) applySpring(&departure,GameTime(0));
    lastRay=Forward(transform,0);
    float vertical=dot(lastRay,normal);
    // Within 20 degrees of the new down direction prefer Relative Pitch.
    keepAim=AIM_DIRECTION || -vertical<=.93969262f;
    finalView=vertical<.999999f && vertical>-.999999f
        ? LookRotation(lastRay,normal,0) : tracked;
    changing=player;
    wallTurn=0;
    JumpTo(player,wall,normal,forced,method);
    if(!wallTurn) changing=0;
}

Object CompareTurn(Object player,Object turn,Object method) {
    if(changing==player) wallTurn=turn;
    return StartTurn(player,turn,method);
}

// JumpToWall yields once before computing both endpoints. At the first
// tick choose the smaller full turn, then use Instant for this change only.
float TurnDelta(Object turn) {
    if(turn==wallTurn) {
        Rotation start=*(Rotation*)((char*)turn+0x5c);
        Rotation end=*(Rotation*)((char*)turn+0x7c);
        if(!AIM_DIRECTION && similarity(tracked,finalView)<=similarity(start,end)+1e-6f)
            keepAim=0;
        *(int*)((char*)turn+0x6c)=1;
        wallTurn=0;
    }
    return UnscaledDelta(0);
}

static void alignAim(Object player,Position d) {
    float x=dot(d,BodyRight(player,0)), z=dot(d,BodyForward(player,0));
    float y=dot(d,BodyUp(player,0));
    float flat=__builtin_sqrtf(x*x+z*z);
    const float degrees=57.29578f;
    if(flat>.0015f) {
        Object body=*(Object*)((char*)player+0x30);
        Position angles=LocalAngles(body,0);
        angles.y+=degrees*AimAtan(x,z,0);
        *(float*)((char*)player+0x134)=angles.y;
        SetAngles(body,angles,0);
    }
    Object look=*(Object*)((char*)player+0x60);
    // Stock mouse look stops five degrees short of the new vertical.
    // Allow the controller to retain the exact direction after handoff.
    if(extendedLook!=look) {
        originalMin=*(float*)((char*)look+0x18);
        originalMax=*(float*)((char*)look+0x1c);
        extendedLook=look;
    }
    *(float*)((char*)look+0x18)=-90.f;
    *(float*)((char*)look+0x1c)=90.f;
    ForceLook(look,degrees*AimAtan(y,flat,0),0);
}

static int trackAim(Object transform,View *original) {
    Object player=Player(0);
    if(extendedLook && !flexActive) {
        if(player && member(player,0x60)==extendedLook) {
            *(float*)((char*)extendedLook+0x18)=originalMin;
            *(float*)((char*)extendedLook+0x1c)=originalMax;
        }
        extendedLook=0;
    }
    if(!flexActive || changing!=player) changing=wallTurn=0;
    if(!flexActive || spring.player!=player) spring.player=0;
    int landed=changing && !wallTurn && !Rotating(player,0);
    if(!landed && !spring.player) return 0;
    float time=GameTime(0);
    if(landed) {
        changing=0;
        if(keepAim) alignAim(player,lastRay);
    }
    GetPosition(transform,&original->eye,0);
    GetRotation(transform,&original->pose,0);
    if(landed) {
        Position a=departure.eye,b=original->eye;
        Rotation q=original->pose;
        spring.player=player;
        spring.start=time;
        spring.offset.eye=(Position){a.x-b.x,a.y-b.y,a.z-b.z};
        spring.offset.pose=compose(departure.pose,(Rotation){-q.x,-q.y,-q.z,q.w});
    }
    View view=*original;
    applySpring(&view,time);
    if(!spring.player) return 0;
    SetPosition(transform,&view.eye,0);
    SetRotation(transform,&view.pose,0);
    return 1;
}
