#include <assert.h>
#include "_cjc/capture_debug.h"

int main(void) {
    assert(!flex_game_frozen());
    assert(flex_toggle_game_freeze() && flex_game_frozen());
    assert(flex_frozen_scope_fov(0, 90) == -1);
    float preview = flex_frozen_scope_fov(.2f, 90);
    assert(preview > 90 && flex_frozen_scope_fov(0, 90) == preview);
    assert(!flex_toggle_game_freeze());
    assert(flex_toggle_game_freeze());
    assert(flex_frozen_scope_fov(0, 90) == -1);
    assert(!flex_toggle_game_freeze());

    assert(FLEX_DEBUG_SERIAL == 8 && FLEX_DEBUG_WORDS == 9);
    assert(flex_capture_debug_word(9) == 0);
    for (int frame = 0; frame < 2; ++frame) {
        for (int i = 0; i < 8; ++i) flex_debug_frame[i] = 100+i;
        flex_debug_present();
        assert(flex_capture_debug_word(8) == 2);
        for (int i = 0; i < 8; ++i) {
            assert(flex_capture_debug_word(i) == 100+i);
            assert(!flex_debug_frame[i]);
        }
    }
    flex_debug_present();
    assert(flex_capture_debug_word(8) == 4);
    for (int i = 0; i < 8; ++i) assert(!flex_capture_debug_word(i));
}
