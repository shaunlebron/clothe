// Independent reference for the Win64 camera before Face.h.cjc.
static float forwardPitchSine(Rotation q,Position up) {
    return 2*(q.x*q.z+q.w*q.y)*up.x + 2*(q.y*q.z-q.w*q.x)*up.y
         + (1-2*(q.x*q.x+q.y*q.y))*up.z;
}

static Rotation turn(Rotation q,int face) {
    const float k=.70710678f;
    float x=q.x,y=q.y,z=q.z,w=q.w;
    switch(face) {
        case 1: return (Rotation){k*(x-z),k*(y+w),k*(z+x),k*(w-y)};
        case 2: return (Rotation){-z,w,x,-y};
        case 3: return (Rotation){k*(x+z),k*(y-w),k*(z-x),k*(w+y)};
        case 4: return (Rotation){k*(x-w),k*(y-z),k*(z+y),k*(w+x)};
        case 5: return (Rotation){k*(x+w),k*(y+z),k*(z-y),k*(w-x)};
        default: return q;
    }
}

static float captureAngle(int size,float degrees) {
    return size ? 90.f + 57.29578f/(size-.5f) : degrees;
}
