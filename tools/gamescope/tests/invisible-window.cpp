#include "invisible_window.h"

#include <cassert>

int main()
{
	assert( window_can_never_be_seen( 0, 1, 1 ) );
	assert( window_can_never_be_seen( 0, 0, 0 ) );
	assert( !window_can_never_be_seen( 0xffffffff, 1, 1 ) );
	assert( !window_can_never_be_seen( 1, 1, 1 ) );
	assert( !window_can_never_be_seen( 0, 1280, 720 ) );
	assert( !window_can_never_be_seen( 0, 1280, 1 ) );
	assert( !window_can_never_be_seen( 0, 1, 720 ) );
	assert( !window_can_never_be_seen( 0xffffffff, 1280, 720 ) );
}
