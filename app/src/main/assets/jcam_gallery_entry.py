"""Select the upstream raster path for inputs without Bayer data, and enable JTL fast paths."""

from concurrent.futures import ThreadPoolExecutor
import ctypes as ct
import gc
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
from types import SimpleNamespace

import cv2
import numpy as np
from PIL import Image
import tifffile

import ort_mobile

# Bind libjtlfast.so (XNNPACK ORT + NEON helpers) when available before loading engine/mobile.
_FAST_LIB = None
_fast_path = Path(os.environ.get("JTL_LIB", "")) / "libjtlfast.so"
if _fast_path.is_file() and os.environ.get("JTL_DISABLE_FAST") != "1":
    try:
        _fast = ct.CDLL(str(_fast_path))
        _ptr = ct.c_void_p
        _f32_ptr = ct.POINTER(ct.c_float)
        _u16_ptr = ct.POINTER(ct.c_uint16)
        _u8_ptr = ct.POINTER(ct.c_uint8)
        for _name, _args, _ret in [
            ("open", [ct.c_char_p], _ptr),
            ("close", [_ptr], None),
            ("error", [], ct.c_char_p),
            ("run", [_ptr, ct.POINTER(ort_mobile.Tensor), ct.c_size_t, ct.POINTER(ct.c_char_p), ct.c_size_t], _ptr),
            ("output", [_ptr, ct.c_size_t, ct.POINTER(ort_mobile.Tensor)], ct.c_int),
            ("release", [_ptr], None),
        ]:
            _fn = getattr(_fast, "jtl_" + _name)
            _fn.argtypes = _args
            _fn.restype = _ret
        _fast.jtl_sample_map_nchw.argtypes = [
            _f32_ptr, ct.c_int, ct.c_int, ct.c_int,
            _f32_ptr, ct.c_int, _f32_ptr, ct.c_int, _f32_ptr,
        ]
        _fast.jtl_sample_map_nchw.restype = None
        _fast.jtl_nchw_to_srgb_u16.argtypes = [
            _f32_ptr, ct.c_int, ct.c_int, ct.c_int, ct.c_int, ct.c_int, ct.c_int, _u16_ptr,
        ]
        _fast.jtl_nchw_to_srgb_u16.restype = None
        _fast.jtl_nchw_to_srgb_u8.argtypes = [
            _f32_ptr, ct.c_int, ct.c_int, ct.c_int, ct.c_int, ct.c_int, ct.c_int, _u8_ptr,
        ]
        _fast.jtl_nchw_to_srgb_u8.restype = None
        _fast.jtl_u16_to_u8.argtypes = [_u16_ptr, _u8_ptr, ct.c_size_t]
        _fast.jtl_u16_to_u8.restype = None
        _fast.jtl_pack_linear_dng_strip.argtypes = [_u16_ptr, ct.c_int, ct.c_int, _u8_ptr]
        _fast.jtl_pack_linear_dng_strip.restype = None
        ort_mobile.lib = _fast
        _FAST_LIB = _fast
    except Exception as _err:
        print(f"[jcam_gallery_entry] libjtlfast fallback: {_err}", file=sys.stderr, flush=True)

import darkroom
import engine
import inspection
import mobile
import sensor
import texture

path = Path(sys.argv[1])
if path.suffix.lower().lstrip(".") not in engine.RAW:
    mobile.first_look = lambda *_args: None
if os.environ.get("JTL_GALLERY_SRGB") == "1":
    engine.ImageCms = SimpleNamespace(
        ImageCmsProfile=lambda profile: profile,
        createProfile=lambda profile: profile,
        profileToProfile=lambda image, *_args, **_kwargs: image,
    )
if "JTL_GALLERY_ISO" in os.environ:
    mobile.eng.texture.source_iso = lambda _path: int(os.environ["JTL_GALLERY_ISO"])

original_save = Image.Image.save


def save_high_quality_jpeg(image, target, format=None, **options):
    if format == "JPEG" and options.get("quality") == 80:
        options.update(quality=100, subsampling=0)
    return original_save(image, target, format, **options)


Image.Image.save = save_high_quality_jpeg


def _cache_camera_fast(image, cancelled):
    # Keep up to 220 MB (covers 12-18 MP float32 RGB) in memory instead of writing/memmapping flash.
    if image.nbytes <= 220 * 1024 ** 2:
        return image
    try:
        if shutil.disk_usage(tempfile.gettempdir()).free < image.nbytes + 128 * 1024 ** 2:
            return None
        with tempfile.TemporaryFile() as store:
            for top in range(0, len(image), 128):
                if cancelled():
                    raise InterruptedError("已取消")
                store.write(memoryview(image[top:top + 128]).cast("B"))
            store.flush()
            return np.memmap(store, dtype="f", mode="r", shape=image.shape)
    except InterruptedError:
        raise
    except OSError:
        return None


engine.cache_camera = _cache_camera_fast


def _model_grade_key(grade):
    return (
        grade.ev,
        grade.brightness,
        grade.contrast,
        grade.saturation,
        grade.vibrance,
        grade.shoulder,
        grade.curves,
        grade.chroma,
    )


def _analyze_preview_fast(self, photo, grade, options=None, inspect=False):
    if options is not None and options.terminate:
        raise InterruptedError("已取消")
    rgb = engine.prepare(photo.proxy, grade)
    key = "landscape" if rgb.shape[1] == 512 else "portrait"
    if options is not None and options.terminate:
        raise InterruptedError("已取消")
    out_names = ["graded_rgb", "fine", "prior", "grid1", "grid2"]
    if inspect:
        out_names = out_names + list(engine.SIGNALS)
    rendered, fine, prior, grid1, grid2, *fields = self.session(key).run(
        out_names, {"linear_rgb": engine.nchw(rgb)}, options
    )
    source = engine.display(rgb[photo.crop])
    codes = np.rint(np.clip(engine.encode(engine.hwc(rendered)[photo.crop]), 0, 1) * 65535).astype("uint16")
    small = np.rint(codes / np.float32(257)).astype("uint8")
    extra = dict(zip(engine.SIGNALS, fields)) if inspect else {}
    extra["proxy_codes"] = codes
    extra["_has_signals"] = inspect
    return grade, small, (engine.hwc(fine), engine.hwc(prior), grid1, grid2), source, extra


engine.Engine.analyze_preview = _analyze_preview_fast


def _sample_map_nchw_fast(field, px, py):
    if _FAST_LIB is None:
        return engine.nchw(engine.sample_map(field, px, py))
    f_arr = np.ascontiguousarray(field, dtype=np.float32)
    px_arr = np.ascontiguousarray(px, dtype=np.float32)
    py_arr = np.ascontiguousarray(py, dtype=np.float32)
    fh, fw, ch = f_arr.shape
    h, w = len(py_arr), len(px_arr)
    out = np.empty((1, ch, h, w), dtype=np.float32)
    _FAST_LIB.jtl_sample_map_nchw(
        f_arr.ctypes.data_as(ct.POINTER(ct.c_float)),
        fh, fw, ch,
        px_arr.ctypes.data_as(ct.POINTER(ct.c_float)), w,
        py_arr.ctypes.data_as(ct.POINTER(ct.c_float)), h,
        out.ctypes.data_as(ct.POINTER(ct.c_float)),
    )
    return out


def _tiles_fast(self, photo, grade, controls, image, already, dest, progress, cancelled, tile=384, options=None, speed=None):
    fine, prior, grid1, grid2 = controls
    height, width = image.shape[:2]
    ph, pw = photo.proxy.shape[:2]
    ys, xs = photo.crop
    sx = (xs.stop - xs.start) / width
    sy = (ys.stop - ys.start) / height
    xmin = -round(xs.start / sx)
    ymin = -round(ys.start / sy)
    xmax = width + round((pw - xs.stop) / sx)
    ymax = height + round((ph - ys.stop) / sy)
    total = ((width + tile - 1) // tile) * ((height + tile - 1) // tile)
    count = 0
    halo = (16 if self.profile == "vivid" else 28) if speed else 32
    atlas = self.folder / "atlas.onnx"
    use_atlas = bool(speed and speed.available(atlas))
    maps = dict(fine_grid=engine.nchw(fine), prior_grid=engine.nchw(prior)) if use_atlas else None
    dest_is_u8 = dest.dtype == np.uint8

    for top in range(0, height, tile):
        for left in range(0, width, tile):
            if cancelled():
                raise InterruptedError("已取消")
            bottom, right = min(height, top + tile), min(width, left + tile)
            first = max(xmin, left - halo)
            last = min(xmax, right + halo)
            upper = max(ymin, top - halo)
            lower = min(ymax, bottom + halo)
            xx = np.arange(first, last, dtype=np.int32)
            yy = np.arange(upper, lower, dtype=np.int32)
            if 0 <= first and last <= width and 0 <= upper and lower <= height:
                sample = image[upper:lower, first:last]
            else:
                sample = image[yy.clip(0, height - 1)[:, None], xx.clip(0, width - 1)[None, :]]
            source = engine.prepare(engine.linear(sample, already), grade, speed)
            px = (xs.start + (xx.astype("f") + 0.5) * sx) / pw
            py = (ys.start + (yy.astype("f") + 0.5) * sy) / ph
            pos = np.empty((1, len(yy), len(xx), 2), dtype="f")
            pos[0, :, :, 0] = 2 * (px - 0.5 * sx / pw) - 1
            pos[0, :, :, 1] = (2 * (py - 0.5 * sy / ph) - 1)[:, None]
            inputs = dict(source=engine.nchw(source), grid1=grid1, grid2=grid2, position=pos)
            result = None
            if use_atlas:
                result = speed.run(atlas, dict(inputs, **maps, uv_x=px, uv_y=py))
            if result is None:
                result = self.session("tile").run(
                    None,
                    dict(inputs, fine=_sample_map_nchw_fast(fine, px, py), prior=_sample_map_nchw_fast(prior, px, py)),
                    options,
                )[0]

            bh = bottom - top
            bw = right - left
            if _FAST_LIB is not None:
                res_c = np.ascontiguousarray(result, dtype=np.float32)
                src_h, src_w = res_c.shape[2], res_c.shape[3]
                if dest_is_u8:
                    out_tile = np.empty((bh, bw, 3), dtype=np.uint8)
                    _FAST_LIB.jtl_nchw_to_srgb_u8(
                        res_c.ctypes.data_as(ct.POINTER(ct.c_float)),
                        src_h, src_w, top - upper, bottom - upper, left - first, right - first,
                        out_tile.ctypes.data_as(ct.POINTER(ct.c_uint8)),
                    )
                else:
                    out_tile = np.empty((bh, bw, 3), dtype=np.uint16)
                    _FAST_LIB.jtl_nchw_to_srgb_u16(
                        res_c.ctypes.data_as(ct.POINTER(ct.c_float)),
                        src_h, src_w, top - upper, bottom - upper, left - first, right - first,
                        out_tile.ctypes.data_as(ct.POINTER(ct.c_uint16)),
                    )
                dest[top:bottom, left:right] = out_tile
            else:
                central = result[0, :, top - upper:bottom - upper, left - first:right - first].transpose(1, 2, 0)
                if dest_is_u8:
                    dest[top:bottom, left:right] = np.rint(np.clip(engine.encode(central), 0, 1) * 255).astype("uint8")
                else:
                    dest[top:bottom, left:right] = np.rint(np.clip(engine.encode(central), 0, 1) * 65535).astype("uint16")
            count += 1
            progress(count, total)


engine.Engine.tiles = _tiles_fast


def _u16_strip_to_u8(strip, dst_u8):
    if _FAST_LIB is not None:
        s = np.ascontiguousarray(strip, dtype=np.uint16)
        _FAST_LIB.jtl_u16_to_u8(
            s.ctypes.data_as(ct.POINTER(ct.c_uint16)),
            dst_u8.ctypes.data_as(ct.POINTER(ct.c_uint8)),
            s.size,
        )
    else:
        dst_u8[...] = ((strip.astype("uint32") + 128) // 257).astype("uint8")


def _pack_dng_strip(strip, out_buf):
    if _FAST_LIB is not None:
        s = np.ascontiguousarray(strip, dtype=np.uint16)
        _FAST_LIB.jtl_pack_linear_dng_strip(
            s.ctypes.data_as(ct.POINTER(ct.c_uint16)),
            s.shape[0], s.shape[1],
            out_buf.ctypes.data_as(ct.POINTER(ct.c_uint8)),
        )
    else:
        shifts = np.arange(9, -1, -1, dtype=np.int32)
        f = strip.astype(np.float32) / 65535
        lin = np.where(f <= 0.04045, f / 12.92, ((f + 0.055) / 1.055) ** 2.4)
        vals = np.rint(lin * 1023).astype(np.uint16)
        bits = (vals[..., None] >> shifts) & 1
        out_buf[...] = np.packbits(bits.reshape(len(strip), -1), axis=1).reshape(-1)


def _export_fast(eng_inst, photo, grade, controls, directory, progress, cancelled, fmt="tiff"):
    if engine.signature(photo.path) != photo.stamp:
        raise ValueError("原文件已改变，请重新打开后再导出。")
    if cancelled():
        raise InterruptedError("已取消")
    raw = photo.path.suffix.lower().lstrip(".") in engine.RAW
    front = 45 if raw else 0
    finish = 92 if grade.grain else 95
    speed = engine.FullSpeed()
    if photo.camera is None:
        image, already = engine.pixels(
            photo.path, False, cancelled,
            lambda done, total: progress(round(front * done / total), 100),
            speed=speed,
        )
    else:
        image = sensor.to_working(*photo.camera, None, cancelled)
        already = True
        front = 0
    height, width = image.shape[:2]
    speed.sessions.clear()
    profile = (engine.ASSETS / "srgb.icc").read_bytes()
    tile_size = 512 if max(height, width) >= 512 else 384

    def alloc_u16_backing(scratch_dir):
        byte_need = height * width * 6
        if byte_need <= 180 * 1024 ** 2:
            return np.empty((height, width, 3), dtype=np.uint16), None
        mm_file = Path(scratch_dir) / "work.u16"
        return np.memmap(mm_file, dtype=np.uint16, mode="w+", shape=(height, width, 3)), mm_file

    def close_backing(arr, backing_file):
        mm = getattr(arr, "_mmap", None)
        if mm is not None:
            mm.close()
        if backing_file is not None:
            Path(backing_file).unlink(missing_ok=True)

    if fmt == "jpeg":
        target = Path(directory) / "render.jpg"
        if not grade.grain:
            u8 = np.empty((height, width, 3), dtype=np.uint8)
            eng_inst.tiles(
                photo, grade, controls, image, already, u8,
                lambda done, total: progress(front + round((finish - front) * done / total), 100),
                cancelled, tile=tile_size, speed=speed,
            )
            del image
            if cancelled():
                raise InterruptedError("已取消")
            progress(96, 100)
            Image.frombuffer("RGB", (width, height), u8, "raw", "RGB", 0, 1).save(
                target, "JPEG", quality=100, subsampling=0, icc_profile=profile
            )
            del u8
        else:
            with tempfile.TemporaryDirectory(prefix=".jtl-", dir=directory) as scratch:
                dest, backing = alloc_u16_backing(scratch)
                try:
                    eng_inst.tiles(
                        photo, grade, controls, image, already, dest,
                        lambda done, total: progress(front + round((finish - front) * done / total), 100),
                        cancelled, tile=tile_size, speed=speed,
                    )
                    del image
                    u8 = np.empty((height, width, 3), dtype=np.uint8)
                    top = 0
                    for strip in texture.grain_strips(dest, grade, photo.iso):
                        if cancelled():
                            raise InterruptedError("已取消")
                        bottom = top + len(strip)
                        _u16_strip_to_u8(strip, u8[top:bottom])
                        top = bottom
                        progress(finish + round((95 - finish) * top / height), 100)
                finally:
                    close_backing(dest, backing)
                    del dest
                if cancelled():
                    raise InterruptedError("已取消")
                progress(96, 100)
                Image.frombuffer("RGB", (width, height), u8, "raw", "RGB", 0, 1).save(
                    target, "JPEG", quality=100, subsampling=0, icc_profile=profile
                )
                del u8
        if engine.signature(photo.path) != photo.stamp:
            target.unlink(missing_ok=True)
            raise ValueError("原文件已改变，未保存成片。")
        progress(100, 100)
        return ("jpeg", target)

    if fmt == "dng":
        target = Path(directory) / "render.pixels"
        row_bytes = (width * 30 + 7) // 8
        with tempfile.TemporaryDirectory(prefix=".jtl-", dir=directory) as scratch:
            dest, backing = alloc_u16_backing(scratch)
            try:
                eng_inst.tiles(
                    photo, grade, controls, image, already, dest,
                    lambda done, total: progress(front + round((finish - front) * done / total), 100),
                    cancelled, tile=tile_size, speed=speed,
                )
                del image
                with target.open("wb") as stream:
                    if grade.grain:
                        top = 0
                        for strip in texture.grain_strips(dest, grade, photo.iso):
                            if cancelled():
                                raise InterruptedError("已取消")
                            buf = np.empty(len(strip) * row_bytes, dtype=np.uint8)
                            _pack_dng_strip(strip, buf)
                            stream.write(memoryview(buf))
                            top += len(strip)
                            progress(finish + round((98 - finish) * top / height), 100)
                    else:
                        for top in range(0, height, 64):
                            if cancelled():
                                raise InterruptedError("已取消")
                            strip = dest[top:top + 64]
                            buf = np.empty(len(strip) * row_bytes, dtype=np.uint8)
                            _pack_dng_strip(strip, buf)
                            stream.write(memoryview(buf))
                            progress(finish + round((98 - finish) * min(height, top + len(strip)) / height), 100)
            finally:
                close_backing(dest, backing)
                del dest
        if cancelled():
            target.unlink(missing_ok=True)
            raise InterruptedError("已取消")
        if engine.signature(photo.path) != photo.stamp:
            target.unlink(missing_ok=True)
            raise ValueError("原文件已改变，未保存成片。")
        progress(100, 100)
        return ("dng", target, width, height)

    # fmt == "tiff": write uncompressed 16-bit TIFF directly without encoding a companion JPEG.
    with tempfile.TemporaryDirectory(prefix=".jtl-", dir=directory) as scratch:
        temp = Path(scratch) / "render.tif"
        dest = tifffile.memmap(
            temp, shape=(height, width, 3), dtype="uint16", photometric="rgb",
            metadata=None, extratags=[(34675, 7, len(profile), profile, False)],
        )
        try:
            eng_inst.tiles(
                photo, grade, controls, image, already, dest,
                lambda done, total: progress(front + round((finish - front) * done / total), 100),
                cancelled, tile=tile_size, speed=speed,
            )
            del image
            if grade.grain:
                top = 0
                for strip in texture.grain_strips(dest, grade, photo.iso):
                    if cancelled():
                        raise InterruptedError("已取消")
                    dest[top:top + len(strip)] = strip
                    top += len(strip)
                    progress(finish + round((98 - finish) * top / height), 100)
            dest.flush()
        finally:
            dest._mmap.close()
            del dest
        if cancelled():
            raise InterruptedError("已取消")
        if engine.signature(photo.path) != photo.stamp:
            raise ValueError("原文件已改变，未保存成片。")
        target = Path(directory) / "render.tif"
        os.replace(temp, target)
        progress(100, 100)
        return ("tiff", target)


def _worker_fast(in_path):
    in_path = Path(in_path).resolve()
    if in_path.suffix.lower() == ".dng":
        decompress = ct.CDLL(os.path.join(os.environ["JTL_LIB"], "libjtlbayer.so")).jtl_expand
        decompress.argtypes = [ct.c_char_p, ct.c_char_p]
        decompress.restype = ct.c_int
        expanded = in_path.with_name("sensor.dng")
        status = decompress(os.fsencode(in_path), os.fsencode(expanded))
        if status < 0:
            raise ValueError("读取 DNG 压缩数据失败")
        if status:
            in_path = expanded
    key = os.environ.get("JTL_PREVIEW_CACHE")
    cached = mobile.read_cached(in_path, key)
    initial = os.environ.get("JTL_INITIAL_PROFILE", "vivid")
    if initial not in engine.PROFILES:
        initial = "vivid"
    models = {initial: engine.Engine(initial)}
    pool = ThreadPoolExecutor(max_workers=1)
    warmup = []

    def warm(orientation):
        warmup.append(pool.submit(models[initial].session, orientation))

    quick = mobile.first_look(in_path, warm) if cached is None else None
    photo = cached or quick or engine.load(in_path)
    mobile.send(
        "source",
        file=mobile.image("source", engine.display(photo.proxy[photo.crop])),
        method=photo.method,
        iso=photo.iso,
        quick=quick is not None,
    )
    scans = {}       # mode -> (model_key, scan)
    renders = {}     # mode -> (model_key, edge, clean_codes, clean_small, grain_key, view_file, base_file, photo_id)
    base_files = {}  # (photo_id, edge) -> filename
    cancel_file = Path("cancel")
    cancel = cancel_file.exists
    exact = None

    def refine():
        result = engine.load(in_path)
        mobile.save_cached(result, key)
        mobile.send("refined")
        return result

    for line in sys.stdin:
        serial = 0
        try:
            cmd = json.loads(line)
            serial = int(cmd["id"])
            mode = cmd["profile"]
            assert mode in engine.PROFILES
            cancel_file.unlink(missing_ok=True)
            action = cmd.get("op", "preview")
            if quick is not None and exact is None and action in ("exact", "export"):
                exact = pool.submit(refine)
            if quick is not None and exact is not None and (exact.done() or action in ("export", "exact")):
                photo = exact.result()
                quick = None
                scans.clear()
                renders.clear()
                base_files.clear()
            if warmup:
                warmup.pop().result()
            if mode not in models:
                models[mode] = engine.Engine(mode)
            model = models[mode]
            values = cmd.get("grade", {}).copy()
            if "curves" in values:
                values["curves"] = tuple(tuple(map(int, q)) for q in values["curves"])
            grade = darkroom.Grade(**values)
            edge = int(cmd.get("edge", 512))
            m_key = _model_grade_key(grade)
            g_key = (grade.grain, grade.grain_iso)
            need_signals = action in ("motion", "scope")

            cached_scan = scans.get(mode)
            if cached_scan is None or cached_scan[0] != m_key or (need_signals and not cached_scan[1][4].get("_has_signals")):
                scan = model.analyze_preview(photo, grade, inspect=need_signals)
                scans[mode] = (m_key, scan)
                renders.pop(mode, None)
            else:
                scan = cached_scan[1]

            if cancel():
                raise InterruptedError()

            if action == "motion":
                mobile.send(
                    "motion",
                    id=serial,
                    file=mobile.mask_sheet(photo, scan, cmd.get("anchor", [0.5, 0.5]), cancel),
                    count=len(inspection.MASK_CYCLE),
                )
                continue

            if action == "scope":
                kind = cmd["layer"]
                index = int(cmd.get("variant", 0))
                anchor = cmd.get("anchor", [0.5, 0.5])
                arr = inspection.draw_layer(photo, scan, kind, index, anchor)
                detail = {}
                if kind == "routing":
                    table = scan[4]["routing_" + str(index)][0]
                    row = min(table.shape[0] - 1, int(anchor[1] * table.shape[0]))
                    col = min(table.shape[1] - 1, int(anchor[0] * table.shape[1]))
                    detail = {"text": f"语义 {row + 1} · 图像 {col + 1} · 权重 {table[row, col]:.4f}"}
                mobile.send("layer", id=serial, file=mobile.image("layer-" + str(serial % 2), arr), **detail)
                continue

            if action == "export":
                fmt = cmd.get("format", "tiff")
                res = _export_fast(
                    model, photo, grade, scan[2], Path.cwd(),
                    lambda n, total: mobile.send("progress", id=serial, value=n * 100 // max(1, total)),
                    cancel, fmt=fmt,
                )
                if res[0] == "dng":
                    mobile.send("exported", id=serial, profile=mode, pixels=res[1].name, width=res[2], height=res[3])
                elif res[0] == "jpeg":
                    mobile.send("exported", id=serial, profile=mode, jpeg=res[1].name)
                else:
                    mobile.send("exported", id=serial, profile=mode, tiff=res[1].name)
                continue

            photo_id = id(photo)
            cached_render = renders.get(mode)
            if cached_render is not None and cached_render[0] == m_key and cached_render[1] == edge and cached_render[7] == photo_id:
                _, _, clean_codes, clean_small, old_g_key, view_file, base_file, _ = cached_render
                if old_g_key != g_key:
                    base_size = scan[3].shape[1::-1]
                    native_edge = photo.full_scale * max(base_size)
                    height, width = clean_codes.shape[:2]
                    method = cv2.INTER_AREA if max(height, width) >= max(base_size) else cv2.INTER_LINEAR
                    view = texture.preview_codes(clean_codes, grade, photo.iso, native_edge / max(height, width))
                    small = cv2.resize(view, base_size, interpolation=method)
                    scan = (grade, small, scan[2], scan[3], dict(scan[4], clean=clean_small))
                    scans[mode] = (m_key, scan)
                    view_file = mobile.image("view-" + mode, view)
                    renders[mode] = (m_key, edge, clean_codes, clean_small, g_key, view_file, base_file, photo_id)
            else:
                if cancel():
                    raise InterruptedError()
                _, _, controls, source_img, fields = scan
                inp = engine.preview_input(photo, edge, cancel)
                height, width = inp.shape[:2]
                base_size = source_img.shape[1::-1]
                native_edge = photo.full_scale * max(base_size)
                if native_edge >= max(base_size) and edge <= max(base_size):
                    codes = engine.fit_edge(fields["proxy_codes"], edge)
                else:
                    codes = np.empty((height, width, 3), "uint16")
                    model.tiles(photo, grade, controls, inp, True, codes, lambda *_: None, cancel)
                if cancel():
                    raise InterruptedError()
                method = cv2.INTER_AREA if max(height, width) >= max(base_size) else cv2.INTER_LINEAR
                clean_small = np.rint(cv2.resize(codes, base_size, interpolation=method) / 257.0).astype("uint8")
                view = texture.preview_codes(codes, grade, photo.iso, native_edge / max(height, width))
                small = cv2.resize(view, base_size, interpolation=method)
                scan = (grade, small, controls, source_img, dict(fields, clean=clean_small))
                scans[mode] = (m_key, scan)
                view_file = mobile.image("view-" + mode, view)
                base_key = (photo_id, edge)
                base_file = base_files.get(base_key)
                if base_file is None:
                    tag = "exact" if quick is None else "quick"
                    base_file = mobile.image(f"input-{tag}-{edge}", engine.display(inp))
                    base_files[base_key] = base_file
                renders[mode] = (m_key, edge, codes, clean_small, g_key, view_file, base_file, photo_id)

            mobile.send(
                "view",
                id=serial,
                file=renders[mode][5],
                source=renders[mode][6],
                tables=mobile.curve_tables(grade),
                quick=quick is not None,
            )
            if quick is not None and exact is None:
                exact = pool.submit(refine)
        except InterruptedError:
            cancel_file.unlink(missing_ok=True)
            mobile.send("cancelled", id=serial)
        except Exception as exc:
            mobile.send("error", id=serial, text=str(exc))

    pool.shutdown(wait=True)
    models.clear()
    ct.CDLL(os.path.join(os.environ["JTL_LIB"], "libjtlbayer.so")).jtl_release_bayer()


try:
    _worker_fast(path)
except Exception as error:
    mobile.send("error", id=0, text=str(error))
    raise SystemExit(1) from error
