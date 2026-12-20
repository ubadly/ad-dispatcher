package com.addispatcher.tv.preview;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import com.addispatcher.tv.core.Logs;

import java.io.ByteArrayOutputStream;

/**
 * 屏幕截图：按系统 View 树原始层级绘制当前窗口，压缩为 JPEG，硬性限制单帧 60KB。
 *
 * 电视端 UI 会整体旋转以适配竖装/倒装；后台预览要按操作者正常视角展示，
 * 所以抓帧完成后会按当前 UI 旋转角度做反向校正，保证 Web 看到的画面始终是正的。
 *
 * 策略（恢复 302bfad 已验证实现 + 图片时段修复）：
 * - 视频时段（容器内有 TextureView）：补帧画真实视频帧，隐藏整个 player_container
 *   避免 root.draw 把 TextureView 空白/holder 黑底画在补帧之上（视频预览黑屏根因）。
 * - 图片/网页时段（容器内无 TextureView）：不隐藏容器，ImageView 内容随 root.draw 正常出图
 *   （旧实现无条件隐藏容器，图片时段预览全黑）。
 * - ImageView 统一切软件层：硬件层内容软件绘制拿不到（图片时段另一处黑屏来源）。
 */
public final class PreviewCapture {
    private PreviewCapture() {}

    /** 单帧上传硬性上限：60KB（与后端 preview.MaxFrameBytes 一致）。 */
    public static final int MAX_FRAME_BYTES = 60 * 1024;

    private static final class OverlayView {
        final View view;
        final int originalVisibility;

        OverlayView(View view) {
            this.view = view;
            this.originalVisibility = view == null ? View.GONE : view.getVisibility();
        }
    }

    /** 判断当前窗口是否包含视频 TextureView；视频预览必须等待渲染回调帧。 */
    public static boolean hasTextureView(View root) {
        if (root == null) return false;
        java.util.List<TextureView> textures = new java.util.ArrayList<TextureView>();
        collectTextureViews(root, textures);
        return !textures.isEmpty();
    }

    /** 抓取当前窗口并编码为 JPEG。 */
    public static byte[] capture(View root, int maxWidth, int quality) {
        if (root == null) return null;
        int w = root.getWidth();
        int h = root.getHeight();
        if (w <= 0 || h <= 0) return null;

        int targetW = Math.max(1, Math.min(w, maxWidth > 0 ? maxWidth : 480));
        float scale = (float) targetW / (float) w;
        int targetH = Math.max(1, Math.round(h * scale));

        Bitmap bitmap = null;
        ViewGroup rotateRoot = findRotateRoot(root);
        ViewGroup playerRoot = findPlayerRoot(rotateRoot);
        java.util.List<TextureView> textures = new java.util.ArrayList<TextureView>();
        collectTextureViews(root, textures);
        boolean hasVideoSurface = false;
        if (playerRoot != null) {
            for (TextureView tv : textures) {
                if (isDescendant(tv, playerRoot)) { hasVideoSurface = true; break; }
            }
        }
        java.util.List<OverlayView> overlays = new java.util.ArrayList<OverlayView>();
        try {
            bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.BLACK);

            // TextureView 不能参与 root.draw；视频帧必须在 UI 绘制完成后最后覆盖，
            // 否则 root.draw 的黑色 player_container 会把真实视频帧重新盖掉。

            // 再画整棵 UI：控制栏与焦点框随 View 树一起绘制，远程预览能看到选中态。
            // 只在视频时段隐藏 player_container；图片/网页时段容器必须可见。
            int playerVisibility = playerRoot == null ? View.GONE : playerRoot.getVisibility();
            View previewStatusBar = root.findViewById(com.addispatcher.tv.R.id.top_bar);
            View previewControlBar = root.findViewById(com.addispatcher.tv.R.id.bottom_bar);
            int statusBarVisibility = previewStatusBar == null ? View.GONE : previewStatusBar.getVisibility();
            int controlBarVisibility = previewControlBar == null ? View.GONE : previewControlBar.getVisibility();
            // 后台实时预览需要看到广告页完整控制层（标题/API/MQTT/设置/清理缓存），
            // 但不能改变电视端实际 UI；这里只在离屏绘制期间临时显示，finally 恢复原状态。
            if (previewStatusBar != null) previewStatusBar.setVisibility(View.VISIBLE);
            if (previewControlBar != null) previewControlBar.setVisibility(View.VISIBLE);
            Logs.i("video preview compose hasVideo=" + hasVideoSurface + " playerRoot=" + (playerRoot != null)
                    + " root=" + w + "x" + h + " target=" + targetW + "x" + targetH);
            if (playerRoot != null && hasVideoSurface) playerRoot.setVisibility(View.INVISIBLE);
            // 硬件加速下 ImageView 的 Bitmap 可能只在硬件层，软件绘制拿不到：切软件层强制出图。
            // 只动 ImageView，绝不碰 TextureView（切层会销毁其 SurfaceTexture 打断视频）。
            // 先快照每个 ImageView 的原层类型，结束后精确还原（不能一律设 NONE，
            // 否则故意用 HARDWARE 层的视图会被永久破坏）。
            java.util.List<android.widget.ImageView> imageViews = new java.util.ArrayList<android.widget.ImageView>();
            java.util.List<Integer> originalLayerTypes = new java.util.ArrayList<Integer>();
            collectImageViews(root, imageViews);
            for (android.widget.ImageView iv : imageViews) {
                originalLayerTypes.add(iv.getLayerType());
                iv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            }
            try {
                canvas.save();
                canvas.scale(scale, scale);
                root.draw(canvas);
                canvas.restore();
            } finally {
                for (int i = 0; i < imageViews.size(); i++) {
                    imageViews.get(i).setLayerType(originalLayerTypes.get(i), null);
                }
                if (playerRoot != null) playerRoot.setVisibility(playerVisibility);
                if (previewStatusBar != null) previewStatusBar.setVisibility(statusBarVisibility);
                if (previewControlBar != null) previewControlBar.setVisibility(controlBarVisibility);
            }

            if (hasVideoSurface) {
                // 必须最后合成视频帧，避免 root.draw 的播放器黑底覆盖它。
                overlayTextureViews(root, canvas, scale);
                // TextureView 通常是全屏矩形，合成后会盖住控制层；最后重绘顶部状态栏
                // 和底部控制栏，保证视频预览与图片预览显示同样的广告页 UI。
                drawPreviewChrome(root, canvas, previewStatusBar, previewControlBar, scale);
            }
            return compress(bitmap, quality);
        } catch (Throwable t) {
            return null;
        } finally {
            restoreOverlayVisibility(overlays);
            if (bitmap != null) bitmap.recycle();
        }
    }

    /** 当前布局里的整体旋转容器。 */
    private static ViewGroup findRotateRoot(View root) {
        if (root == null) return null;
        View view = root.findViewById(com.addispatcher.tv.R.id.rotate_root);
        return view instanceof ViewGroup ? (ViewGroup) view : null;
    }

    /** 只有主播放页存在 player_container 时，才处理播放器顶层控件。设置页直接整屏抓帧。 */
    private static ViewGroup findPlayerRoot(ViewGroup rotateRoot) {
        if (rotateRoot == null) return null;
        View view = rotateRoot.findViewById(com.addispatcher.tv.R.id.player_container);
        return view instanceof ViewGroup ? (ViewGroup) view : null;
    }

    /**
     * 收集播放器容器内真正覆盖在视频上的控件。
     * rotate_root 本身不能被当成 overlay，否则会把播放容器也二次绘制。
     */
    private static void collectOverlayViews(ViewGroup playerRoot, java.util.List<OverlayView> out) {
        ViewGroup parent = playerRoot.getParent() instanceof ViewGroup
                ? (ViewGroup) playerRoot.getParent() : playerRoot;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child == playerRoot || child.getId() == com.addispatcher.tv.R.id.player_container) continue;
            if (child instanceof TextureView) continue;
            out.add(new OverlayView(child));
        }
    }

    private static void hideOverlayViews(java.util.List<OverlayView> views) {
        for (OverlayView item : views) {
            if (item.view != null) item.view.setVisibility(View.INVISIBLE);
        }
    }

    private static void restoreOverlayVisibility(java.util.List<OverlayView> views) {
        for (OverlayView item : views) {
            if (item.view != null) item.view.setVisibility(item.originalVisibility);
        }
    }

    /** 视频帧覆盖全屏后，重新绘制广告页顶部/底部控制层。 */
    private static void drawPreviewChrome(View root, Canvas canvas, View topBar, View bottomBar, float scale) {
        drawPreviewBar(root, canvas, topBar, scale);
        drawPreviewBar(root, canvas, bottomBar, scale);
    }

    private static void drawPreviewBar(View root, Canvas canvas, View bar, float scale) {
        if (root == null || bar == null) return;
        int old = bar.getVisibility();
        bar.setVisibility(View.VISIBLE);
        int[] rootLoc = new int[2];
        int[] barLoc = new int[2];
        root.getLocationOnScreen(rootLoc);
        bar.getLocationOnScreen(barLoc);
        canvas.save();
        canvas.scale(scale, scale);
        canvas.translate(barLoc[0] - rootLoc[0], barLoc[1] - rootLoc[1]);
        bar.draw(canvas);
        canvas.restore();
        bar.setVisibility(old);
    }

    /** 按父容器矩阵绘制控制栏，确保整体旋转后控制栏位置和方向与真机一致。 */
    private static void drawOverlaysWithParentTransform(ViewGroup rotateRoot,
                                                        java.util.List<OverlayView> overlays,
                                                        Canvas canvas, float scale) {
        if (overlays == null || overlays.isEmpty()) return;
        canvas.save();
        canvas.scale(scale, scale);
        if (rotateRoot != null) {
            canvas.translate(rotateRoot.getLeft(), rotateRoot.getTop());
            Matrix matrix = rotateRoot.getMatrix();
            if (matrix != null) canvas.concat(matrix);
        }
        for (OverlayView item : overlays) {
            View child = item.view;
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            canvas.save();
            canvas.translate(child.getLeft(), child.getTop());
            child.draw(canvas);
            canvas.restore();
        }
        canvas.restore();
    }

    /** 把 TextureView 当前纹理画面合成到截图对应位置。 */
    private static void overlayTextureViews(View root, Canvas canvas, float scale) {
        java.util.List<TextureView> textures = new java.util.ArrayList<TextureView>();
        collectTextureViews(root, textures);
        if (textures.isEmpty()) return;

        int[] rootLoc = new int[2];
        root.getLocationOnScreen(rootLoc);

        for (TextureView tv : textures) {
            if (tv.getVisibility() != View.VISIBLE || tv.getWidth() <= 0 || tv.getHeight() <= 0) continue;
            if (!tv.isAttachedToWindow()) continue;

            int[] loc = new int[2];
            tv.getLocationOnScreen(loc);
            int left = Math.round((loc[0] - rootLoc[0]) * scale);
            int top = Math.round((loc[1] - rootLoc[1]) * scale);
            int targetW = Math.max(1, Math.round(tv.getWidth() * scale));
            int targetH = Math.max(1, Math.round(tv.getHeight() * scale));
            Bitmap sourceFrame = null;
            Bitmap drawFrame = null;
            String frameSource = "none";
            try {
                // 优先取 Player 回调路径缓存的帧（部分 ROM 轮询路径 getBitmap 花屏/黑帧）。
                // takePreviewFrame() 会转移所有权，当前方法结束后由这里统一回收。
                sourceFrame = com.addispatcher.tv.player.Player.takePreviewFrame();
                if (!isLikelyBlack(sourceFrame)) frameSource = "texture_callback";
                if (isLikelyBlack(sourceFrame)) {
                    if (sourceFrame != null && !sourceFrame.isRecycled()) sourceFrame.recycle();
                    sourceFrame = null;
                }
                if (sourceFrame == null) {
                    sourceFrame = com.addispatcher.tv.player.Player.captureVideoFrameFallback(targetW, targetH);
                    if (sourceFrame != null && !isLikelyBlack(sourceFrame)) frameSource = "metadata_retriever";
                }
                if (sourceFrame == null) {
                    sourceFrame = tv.getBitmap(Math.max(1, tv.getWidth()), Math.max(1, tv.getHeight()));
                    if (isLikelyBlack(sourceFrame)) {
                        if (sourceFrame != null && !sourceFrame.isRecycled()) sourceFrame.recycle();
                        sourceFrame = null;
                    }
                }
                if (sourceFrame == null) sourceFrame = tv.getBitmap();
                if (sourceFrame != null && !sourceFrame.isRecycled()) {
                    if ("none".equals(frameSource)) frameSource = "texture_bitmap";
                    Logs.i("video preview frame source=" + frameSource + " luma=" + sampleLuma(sourceFrame));
                    // getBitmap 返回的是未旋转的视频原始帧；按当前 UI 旋转角校正成操作者视角。
                    drawFrame = rotateBitmap(sourceFrame, com.addispatcher.tv.core.Config.currentUIRotation);
                    canvas.drawBitmap(drawFrame, null,
                            new RectF(left, top, left + targetW, top + targetH), null);
                }
            } catch (Throwable ignored) {
                // 某些 ROM 在 SurfaceTexture 尚未就绪时 getBitmap 会失败，跳过本帧纹理。
            } finally {
                if (drawFrame != null && !drawFrame.isRecycled()) drawFrame.recycle();
                if (sourceFrame != null && sourceFrame != drawFrame && !sourceFrame.isRecycled()) {
                    sourceFrame.recycle();
                }
            }
        }
    }

    private static void collectTextureViews(View view, java.util.List<TextureView> out) {
        if (view == null) return;
        if (view instanceof TextureView) {
            out.add((TextureView) view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTextureViews(group.getChildAt(i), out);
            }
        }
    }

    /** 判断 view 是否在祖先视图内（含自身）。 */
    private static boolean isDescendant(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        for (View v = view; v != null; v = (View) v.getParent()) {
            if (v == ancestor) return true;
        }
        return false;
    }

    /** 收集 View 树内全部 ImageView（截图前切软件层用；TextureView 绝不处理）。 */
    private static void collectImageViews(View view, java.util.List<android.widget.ImageView> out) {
        if (view == null) return;
        if (view instanceof android.widget.ImageView) {
            out.add((android.widget.ImageView) view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectImageViews(group.getChildAt(i), out);
            }
        }
    }

    private static int sampleLuma(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return 0;
        int[] xs = {bitmap.getWidth() / 4, bitmap.getWidth() / 2, bitmap.getWidth() * 3 / 4};
        int[] ys = {bitmap.getHeight() / 4, bitmap.getHeight() / 2, bitmap.getHeight() * 3 / 4};
        int total = 0;
        int count = 0;
        for (int x : xs) for (int y : ys) {
            int c = bitmap.getPixel(Math.max(0, Math.min(bitmap.getWidth() - 1, x)),
                    Math.max(0, Math.min(bitmap.getHeight() - 1, y)));
            total += (((c >> 16) & 0xff) * 3 + ((c >> 8) & 0xff) * 6 + (c & 0xff)) / 10;
            count++;
        }
        return count == 0 ? 0 : total / count;
    }

    private static boolean isLikelyBlack(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return true;
        int[] xs = {bitmap.getWidth() / 4, bitmap.getWidth() / 2, bitmap.getWidth() * 3 / 4};
        int[] ys = {bitmap.getHeight() / 4, bitmap.getHeight() / 2, bitmap.getHeight() * 3 / 4};
        int max = 0;
        for (int x : xs) {
            for (int y : ys) {
                int c = bitmap.getPixel(Math.max(0, Math.min(bitmap.getWidth() - 1, x)),
                        Math.max(0, Math.min(bitmap.getHeight() - 1, y)));
                max = Math.max(max, ((c >> 16) & 0xff) + ((c >> 8) & 0xff) + (c & 0xff));
            }
        }
        return max < 24;
    }

    private static Bitmap rotateBitmap(Bitmap source, float degrees) {
        if (source == null || source.isRecycled() || degrees == 0f) return source;
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
        return rotated == null ? source : rotated;
    }

    /** 压缩到 60KB 以内：逐档降质量至 20，再逐步缩小尺寸。 */
    private static byte[] compress(Bitmap src, int quality) {
        int q = clampQuality(quality);
        byte[] data = encode(src, q);
        if (data == null || data.length <= MAX_FRAME_BYTES) return data;

        for (int qq = q - 5; qq >= 20; qq -= 5) {
            data = encode(src, qq);
            if (data != null && data.length <= MAX_FRAME_BYTES) return data;
        }

        int[] widths = {320, 256, 192, 128, 96, 64, 48};
        for (int width : widths) {
            if (width >= src.getWidth()) continue;
            byte[] scaled = encodeScaled(src, width, 20);
            if (scaled == null) continue;
            data = scaled;
            if (scaled.length <= MAX_FRAME_BYTES) return scaled;
        }
        return data;
    }

    private static byte[] encodeScaled(Bitmap src, int width, int q) {
        float s = (float) width / (float) src.getWidth();
        int height = Math.max(1, Math.round(src.getHeight() * s));
        Bitmap small = Bitmap.createScaledBitmap(src, width, height, true);
        try {
            return encode(small, q);
        } finally {
            small.recycle();
        }
    }

    private static byte[] encode(Bitmap bmp, int q) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, q, out)) return null;
        return out.toByteArray();
    }

    private static int clampQuality(int q) {
        if (q <= 0) return 45;
        if (q < 20) return 20;
        if (q > 80) return 80;
        return q;
    }
}
