/* Original functions before CJC adoption. The public header supplies the state layout. */
/* Horizontal ray slope per unit screen radius at the aim point. */
static inline float flex_center_slope(float degrees, float pitch, float zoom,
    float endpoint, float stock_slope)
{
    const float pi = 3.14159265358979323846f;
    if (zoom < -1) zoom = degrees > 180 ? -(360-degrees)/180 : -1;
    float m = zoom >= 0 ? 1-zoom*0.5f : 1-zoom;
    float scale = degrees >= 360 ? pi : 2*atanf(tanf(degrees*pi/720)/m);
    float slope = scale;
    if (m != 1 || (degrees == 360 && endpoint < 1)) {
        float k = fminf(1, fabsf(pitch)/(pi*0.5f));
        slope *= m*(1-0.5f*k)*(1+k);
        slope += fmaxf(0,endpoint)*(scale-slope);
    }
    return slope + fmaxf(0,-endpoint)*(stock_slope-slope);
}

static inline float flex_front_zoom_weight(float stock_slope, float center_slope)
{
    float magnification = stock_slope / center_slope;
    float t = fminf(1, fmaxf(0, (magnification-0.5f)/0.3f));
    return t*t*(3-2*t);
}

static float flex_zoom_slope(float degrees, float pitch, float zoom)
{
    return flex_center_slope(degrees, pitch, zoom, degrees == 360 && (zoom < -1 || zoom == 0), 0);
}
static inline float flex_quintic_ease(float t)
{
    return t*t*t*(t*(6*t-15)+10);
}

static inline float flex_zoom_update(struct flex_zoom_return *state, int scoped,
    float target, float perspective, float pitch, float zoom, double now,
    float duration_ms, int quintic)
{
    float t;
    if (target < 20 || target > 360) {
        state->scoped = state->returning = 0;
        return target;
    }
    if (scoped) {
        state->scoped_perspective = perspective;
        state->scoped = 1;
        state->returning = 0;
        return target;
    }
    if (state->scoped) {
        float lo = 0.01f, hi = 179, slope = tanf(state->scoped_perspective*0.008726646259971648f);
        int i;
        /* Equal centre magnification avoids a jump in the aiming area. */
        for (i = 0; i < 24; ++i) {
            float mid = (lo+hi)*0.5f;
            if (flex_zoom_slope(mid, pitch, zoom) < slope) lo = mid; else hi = mid;
        }
        state->initial = (lo+hi)*0.5f;
        state->scoped = 0;
        state->returning = 1;
        state->started = now;
    }
    if (!state->returning) return target;
    t = (float)((now-state->started)/duration_ms);
    if (t >= 1 || t < 0) { state->returning = 0; return target; }
    /* Halo observer's rest-to-rest polynomial; Q3 interpolates FOV linearly. */
    if (quintic) t = flex_quintic_ease(t);
    return state->initial+(target-state->initial)*t;
}
