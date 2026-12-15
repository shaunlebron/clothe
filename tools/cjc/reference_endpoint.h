/* Original functions before CJC adoption. The public header supplies the state layout. */
static inline float flex_transition_update(struct flex_endpoint *state, int target, double now)
{
    if (!state->initialized) {
        state->initialized = 1;
        state->progress = target;
    } else {
        float step = (float)fmax(0.0, now - state->last_ms) / 200.0f;
        if (state->progress < state->target)
            state->progress = fminf(state->target, state->progress + step);
        else
            state->progress = fmaxf(state->target, state->progress - step);
    }
    state->target = target;
    state->last_ms = now;
    float t = fabsf(state->progress);
    return copysignf(t*t*(3.0f-2.0f*t), state->progress);
}
static inline float flex_endpoint_update(struct flex_endpoint *state, float selected, double now)
{
    return flex_transition_update(state, selected == 360, now);
}

/* The lower endpoint runs from stock (-1) to the fitted Flex view (0). */
static inline float flex_lower_blend_weight(float endpoint)
{
    return fminf(1, fmaxf(0, 1 + endpoint));
}

/* The stock blend stays within the fitted Flex view. Only the panorama
   handoff needs the conservative all-face mask. */
static inline int flex_panorama_morphing(float degrees, float blend)
{
    return blend >= 0 && blend != (degrees == 360 ? 1.0f : 0.0f);
}
