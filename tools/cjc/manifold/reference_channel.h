// The player requests a capture plan before it draws. Metal uses the
// matching slot when Unity submits the color passes a few frames later.
enum { Slots=32, TagWidth=137, TagHeight=31 };
typedef struct {
    unsigned serial;
    int width,height;
    float fov,pitchSine,gameTime;
    int paused;
} Request;
typedef struct {
    unsigned serial;
    int mask,side,detail,freeze,snapshot;
    float hud;
} Reply;

typedef struct { float intensity,vignette,brightness,contrast; } Grade;
enum { GradeOffset=sizeof(Request)+sizeof(Reply) };
