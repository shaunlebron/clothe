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

static View departure;

#if GRAVITY
#define HeldInput Jump
#else
#define HeldInput Button
#endif
#define ObjectAt(p,n) ((Object*)((char*)(p)+(n)))
#define RotationAt(p,n) ((Rotation*)((char*)(p)+(n)))
#define IntAt(p,n) ((int*)((char*)(p)+(n)))
#define FloatAt(p,n) ((float*)((char*)(p)+(n)))
