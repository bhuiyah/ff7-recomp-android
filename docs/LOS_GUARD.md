# The LOS guard: ART's large object space over ff7_en.exe

Since 2.0.50 the game's process crashed again and again with the second screen on, in the DS view
and with panels alike (AYN Thor, Android 13, 2.0.58). `LosGuard.java` is the fix.

## Symptoms

| Kind | Sign |
|---|---|
| Java | `ArrayIndexOutOfBoundsException: length=0; index=2367` in `DsView.strip` (`DsView.java:334`). 2367 = 28·84 + 15 is the first pixel of Cloud's face: the sprite has `w=84` but its `px.length` reads 0, impossible in Java (`DsArt.Sprite.cut` always allocates 84×96). |
| Native, hwui | SIGSEGV in `GrSkSLFP::Impl::emitCode` on the RenderThread, abort message `Scudo ERROR: corrupted chunk header`. |
| Native, game | `STOP: ICALL to unlifted VA 0x00000000 from func 0x0067DB30`, once `ITAIL to 0xFF`; SIGSEGV in `sub_0075F263`. The game's function pointers and data read 0 or junk. |

## Cause

The memory maps of both tombstones:

```
00010000-00400000  [anon:dalvik-free list large object space]
00400000-00f6f000  (no name)   <- ff7_en.exe, "[pe] ff7_en.exe mapped at 0x00400000, span 0xB6F000"
00f6f000-30010000  [anon:dalvik-free list large object space]
38100000-62100000  guest arena + VirtualAlloc   (MAP_FIXED_NOREPLACE: fine)
6b000000-6b010000  FFNx's static block          (MAP_FIXED_NOREPLACE: fine)
```

1. The app process inherits from the zygote ART's free-list **large object space** (LOS), on the
   Thor `[0x00010000, 0x30010000)`. Primitive arrays of 12 KB or more and large Strings live there
   and are never moved by the GC.
2. The PE loader maps the exe at its fixed VA `0x00400000` with `MAP_FIXED`, in the middle of that
   space (with `NOREPLACE` the map would fail and the game would not start). ART is not told.
3. `FreeListSpace` allocates best-fit in its free blocks, else from the bottom up. There are about
   `0x400000 - 0x10000` = **3.9 MB** below the exe. Once more large objects than that are alive
   (plus fragmentation), ART places Java arrays **inside the exe's `.data/.bss`**:
   - the game writes its globals over Java arrays (an array header zeroed: `length=0`);
   - Java writes pixels and bytes over the game's variables (a function pointer zeroed: ICALL 0);
   - freeing an object there `madvise(MADV_DONTNEED)`s the game's pages to zero.
4. Only with the second screen, and only lately, because its Java side allocates many large arrays:
   `DsArt.load` (2.0.50; the DS view is the default since 2.0.51) takes about 15 `int[256×256]`
   sheets (≈3.8 MB) and then the 9 faces **last**, exactly the arrays that cross 3.9 MB, matching
   the crash at Cloud's face. Panels: `WorldMap`, `WorldGround` (2.0.50), `GameFont` (several
   512 KB arrays), `Portraits`, mod art through `nativeArtPixels` (HD mods: MBs per picture), the
   area map's JSON strings. The bug is as old as the exe at `0x400000`; 2.0.50+ only pushes the
   allocations past the threshold.

Checked and ruled out: the guest arena, `ff7_virtual_init` and FFNx's block all use
`MAP_FIXED_NOREPLACE`; the companion snapshot and the area map geometry are locked (`g_snap_lock`,
`g_lock`); JNI only copies into Java arrays (`Set*ArrayRegion`).

## Fix

First thing in the `:game` process (`GameActivity.onCreate`, also `CompanionHostActivity.onCreate`),
before `libff7` loads and before `nativeStart` maps the exe, `LosGuard.install` takes one
`byte[0x01000000]` (16 MiB) and keeps it in a static field for the life of the process. It starts at
the LOS's current top `E`; with `E <= 0x400000` it covers `[0x400000, 0xF6F000)` with room to spare,
so ART sees the exe's range as in use and never places or frees anything there.

- The guard's contents become the exe once it is mapped over them. Nothing reads them, and the
  array's header lies at `E`, below the exe. A `byte[]` holds no references, so the GC never scans it.
- Cost: 16 MB of the `:game` Java heap.
- Nothing of 12 KB or more is allocated before the guard (`/proc/self/maps` and `env.txt` are read
  with small buffers).
- No free-list LOS around the exe (another ART, or a LOS with one mmap per object, which cannot land
  on mapped pages): no guard, status `not needed`.
- `install()` catches everything: it runs before `Reports.keepJavaCrashes` and must never stop the game.
- The guard's address comes from `GetPrimitiveArrayCritical` (`Java_com_ff7recomp_LosGuard_nativeAddress`
  in `libff7launcher.so`, loaded after the guard; not in `libff7.so`, which the device builds from the
  kit). Only for the status line.

The status goes to logcat (`FF7LosGuard`) and `files/losguard.txt`, which Report a problem includes:

- `ok at 0x…-0x…`: the guard covers the exe;
- `MISSED at …`: it does not (the LOS was already past `0x400000`): report it;
- `not needed`, `off (FF7_LOS_GUARD=0 in env.txt)`, `held, address unknown`, `FAILED: …`.

Not done, on purpose: catching the broken arrays in `DsView` (the game would still be overwritten);
only allocating less (any future large array brings it back); moving the exe (with
`RECOMP_FLAT_MEMORY` guest VAs are host addresses).

## Testing

`files/env.txt` (pushed with adb) switches, read in Java:

- `FF7_LOS_GUARD=0`: no guard, to compare on the same APK.
- `FF7_TEST_LOS_FILL_MB=N`, debuggable builds only: 15 s after `nativeStart` the game's process takes
  N MB of `byte[256 KB]`, appends to `losguard.txt` how many landed in `[0x400000, 0xF6F000)`, then
  fills them with `0x55` (as DsView's pixels would write over the game).

```bash
E=/sdcard/Android/data/com.ff7recomp/files/env.txt
adb shell "echo FF7_TEST_LOS_FILL_MB=16 > $E; echo FF7_LOS_GUARD=0 >> $E"   # without the guard
# expected: "test fill 16 MB: K of 64 arrays inside the exe range" with K > 0, then a crash
adb shell "echo FF7_TEST_LOS_FILL_MB=64 > $E"                               # with the guard
# expected: "0 of 256 arrays inside", 10 minutes through fields, battles, menus, world map
adb shell rm $E
```

Then: 30 minutes with the DS view and 30 with panels, with HD mods; `losguard.txt` reads `ok at`
with an address at or below `0x400000`.
