#include "app_of_process.h"

#include <cassert>

int main()
{
	assert( app_of_process( 120, 120, 3721977641u ) == 3721977641u );
	assert( app_of_process( 120, 121, 3721977641u ) == 0 );
	assert( app_of_process( 120, 120, 0 ) == 0 );
	assert( app_of_process( 120, 120, 769 ) == 0 );
	assert( app_of_process( -1, -1, 413091 ) == 0 );
	assert( app_of_process( 0, 0, 413091 ) == 0 );
}
