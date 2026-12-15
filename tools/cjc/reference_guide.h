#ifndef REFERENCE_GUIDE_H
#define REFERENCE_GUIDE_H

#include <math.h>
#include <stdlib.h>
#include <string.h>

static inline int reference_keep_stock_frame(void)
{
    const char *setting = getenv("FLEX_STOCK_FRAME");
    return !setting || (strcmp(setting, "0") && strcmp(setting, "false"));
}

/* Zero selects the native renderer. The first outward step starts at its FOV. */
static inline float reference_slider_step(float selected, float home, float delta)
{
    if (delta == 0 || !(home > 0 && home < 180)) return selected;
    float next = fmaxf(home, selected) * expf(delta);
    return next > home ? fminf(360.0f, next) : 0.0f;
}

static inline float reference_guide_fade(float milliseconds_since_release)
{
    float t = fmaxf(0.0f, fminf(1.0f, milliseconds_since_release / 250.0f));
    return 1.0f - t*t*(3.0f - 2.0f*t);
}

#endif
