// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Large blocks grow with room to spare (docs/adr/0056-form-performance.md).
//
// MuPDF makes a document's table of objects one entry longer for every object it adds, with realloc. Android's allocator
// gives a block of that size exactly the pages asked for, and copies it whole to grow it: in a form of 40,000 objects
// nearly 2 MB for each new object, of which filling one field makes dozens. Here a large block that has to move takes a
// quarter more than asked, so the next ones grow in place. Memory never written to costs no RAM.
//
// The linker sends the library's calls of realloc here (--wrap=realloc in build.gradle.kts), so MuPDF stays unmodified.

#include <malloc.h>
#include <stddef.h>
#include <stdint.h>

// The names --wrap gives the function and its replacement.
void *__real_realloc(void *block, size_t size);
void *__wrap_realloc(void *block, size_t size);

// Smaller blocks are cheap to copy, and are most of the calls.
#define LARGE ((size_t)128 * 1024)

void *__wrap_realloc(void *block, size_t size)
{
	size_t usable;

	if (block == NULL || size < LARGE)
		return __real_realloc(block, size);

	usable = malloc_usable_size(block);
	if (size <= usable)
	{
		// Room enough; a block that shrinks to less than half gives the rest back.
		return size >= usable / 2 ? block : __real_realloc(block, size);
	}

	if (size <= SIZE_MAX - size / 4)
	{
		void *grown = __real_realloc(block, size + size / 4);
		if (grown != NULL)
			return grown;
	}
	// No memory for the spare room: exactly what was asked, or the caller hears that there is none.
	return __real_realloc(block, size);
}
