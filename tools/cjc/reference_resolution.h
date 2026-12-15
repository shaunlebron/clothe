/* Original C from b965606fd. The comparison supplies math.h and flex_density. */
/* Powers of sqrt(2), rounded to whole pixels. Sizes are physical pixels. */
static inline int flex_resolution_tier(float pixels, int cap)
{
    int size = 64;
    while (size < pixels && size < cap) {
        int intermediate = (size*181+64)/128;
        if (pixels <= intermediate) {
            size = intermediate;
            break;
        }
        size *= 2;
    }
    return size < cap ? size : cap;
}

/* Mirror symmetry leaves four distinct face densities. Interpolate the baked
   estimates across FOV, absolute camera pitch (radians), and landscape aspect.
   Manual zoom and endpoint morphs can magnify outside the sampled family. */
static inline void flex_face_sizes(int sizes[4], float degrees, float pitch,
    int width, int height, float zoom, float blend, int net, int cap)
{
    float aspect = (float)width / height;
    float f = fmaxf(0, fminf(23, degrees/15-1));
    float p = fminf(4, fabsf(pitch)*2.54647909f);
    float a = fmaxf(0, fminf(4, (aspect-1)*2));
    if (degrees >= 360 && blend == 1) f = 24;
    int fi = (int)f, pi = (int)p, ai = (int)a;
    for (int group=0; group<4; ++group) {
        float pixels = 0, sampled = 0;
        for (int i=0; i<2; ++i) for (int j=0; j<2; ++j) for (int k=0; k<2; ++k) {
            float weight = (i ? f-fi : 1-(f-fi)) * (j ? p-pi : 1-(p-pi)) *
                           (k ? a-ai : 1-(a-ai));
            int density = flex_density[fi+(i && fi<24)][pi+(j && pi<4)][ai+(k && ai<4)][group];
            /* Zero means the face was outside this sample's viewport. */
            if (density) {
                pixels += weight * density;
                sampled += weight;
            }
        }
        if (sampled > 0) pixels *= width/(256.0f*sampled);
        if (net) pixels = width*0.25f;
        else if (degrees < 15 || aspect < 1 || aspect > 3 || zoom >= -1 ||
                 blend < 0 || (blend > 0 && blend < 1)) pixels = cap;
        sizes[group] = flex_resolution_tier(pixels,cap);
    }
}
