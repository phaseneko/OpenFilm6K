package com.openfilm6k.host;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import android.app.AlertDialog;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** per-film pipeline editor: node list (add / reorder / delete), per-node params + alpha,
 *  split-line preview against the original photo */
public class EditorActivity extends Activity {

    // ---------- node model ----------
    static class Node { String type, id; LinkedHashMap<String, Float> p = new LinkedHashMap<String, Float>(); String list = ""; String file; }   // file = per-node lut (lut nodes only; null = the film lut)
    static final String[] TYPES = {"lut", "grade", "glow", "grain", "vig", "sharp", "hue"};
    static final String[] TLABEL = {"tLut", "tGrade", "tGlow", "tGrain", "tVig", "tSharp", "tHue"};   // i18n keys
    static String[] tlTr() {   // translated copy for adapters
        String[] a = new String[TLABEL.length];
        for (int i = 0; i < TLABEL.length; i++) a[i] = L.s(TLABEL[i]);
        return a;
    }
    /** per type: {key, label, min, max, def} — low/mid/high render as checkboxes */
    static final String[][][] PSPEC = {
        {},   // lut strength = universal α
        {{"exposure", "exposure", "-1", "1", "0"}, {"contrast", "contrast", "-1", "1", "0"}, {"saturation", "saturation", "-1", "1", "0"},
         {"temp", "temp", "-4", "4", "0"}, {"tint", "tint", "-1", "1", "0"},
         {"low", "low", "0", "1", "1"}, {"mid", "mid", "0", "1", "1"}, {"high", "high", "0", "1", "1"}},
        {{"threshold", "threshold", "0", "1", "0.6"}, {"thresh2", "thresh2", "0", "1", "1"},
         {"radius", "radius", "0", "100", "8"}, {"mode", "mode", "0", "1", "0"},
         {"r", "rmul", "0", "2", "1"}, {"g", "gmul", "0", "2", "1"}, {"b", "bmul", "0", "2", "1"},
         {"cmix", "cmix", "0", "1", "0"}, {"peak", "peak", "0", "1", "0"}},
        {{"size", "grainSize", "0.5", "8", "1"}, {"mono", "mono", "0", "1", "1"}},
        {{"start", "start", "0", "1", "0"}, {"end", "end", "0", "1", "1"},
         {"r", "red", "0", "0.5", "0"}, {"g", "green", "0", "0.5", "0"}, {"b", "blue", "0", "0.5", "0"}},
        {{"amount", "amount", "-2", "2", "0"}, {"radius", "radius", "0.5", "8", "1.5"}},
        {{"blend", "blendMode", "0", "4", "0"}, {"scale", "scale", "0.5", "3", "1"}},
        {{"hue", "hue", "0", "1", "0.583"}, {"range", "range", "0.02", "0.5", "0.15"},
         {"shift", "shift", "-0.5", "0.5", "0"}, {"exposure", "exposure", "-1", "1", "0"}, {"saturation", "satLabel", "-1", "1", "0"},
         {"low", "low", "0", "1", "1"}, {"mid", "mid", "0", "1", "1"}, {"high", "high", "0", "1", "1"}},
    };

    // ---------- views ----------
    SplitView split;
    Spinner filmSpin, sceneSpin, addSpin;
    Button delBtn;   // enabled only for user-created films
    LinearLayout nodesBox;
    android.widget.ImageView spyChkView;
    android.widget.ImageView ftpChkView;   // title-bar FTP button checkbox half (state = prefs ftp_on)   // title-bar spy button: checkbox half (state = prefs spy_on)
    android.widget.ImageView rewindChkView; // title-bar Rewind button checkbox half (state = prefs rewind_on)
    private final android.os.Handler rewindPushHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable rewindPushRunnable = new Runnable() {
        public void run() { RewindSync.pushNow(getApplicationContext()); }
    };

    /** Coalesce a burst of slot edits into one immediate camera config push. */
    private void scheduleRewindPush() {
        rewindPushHandler.removeCallbacks(rewindPushRunnable);
        rewindPushHandler.postDelayed(rewindPushRunnable, 350);
    }

    @Override
    protected void onDestroy() {
        rewindPushHandler.removeCallbacks(rewindPushRunnable);
        super.onDestroy();
    }
    Spinner spyDirSpin;                    // spy dialog: watched-folder combobox
    android.app.Dialog spyDlg;             // spy dialog handle (reopened after the folder picker returns)
    android.widget.TextView lumaProgView;
    Ux.Progress98 lumaBar;
    android.widget.TextView lumaCntView;
    volatile int lumaBarMax = 1;   // luma dialog: n / total counter like rewind      // luma dialog: win98 segmented bar over the log pane   // luma dialog: transfer log pane (updated from the worker thread via UI thread)
    volatile boolean lumaBusy;              // one transfer session at a time
    volatile boolean lumaCancel;            // set by dialog dismiss; worker polls it

    // renderBtn/annBtn removed with the render group: preview refreshes automatically, annotation kept separate
    // ---------- region annotation ----------
    boolean annMode = false;
    ArrayList<float[]> annRects = new ArrayList<float[]>();   // image pixels x,y,w,h
    ArrayList<String[]> annMeta = new ArrayList<String[]>();  // {scene, film, comment, ts}
    float[] annDragScr = null;                                 // while dragging (screen coords x0,y0,x1,y1)
    static final String ANN_FILE = "/sdcard/OpenFilm6K/annotations.json";
    ArrayList<Node> nodes = new ArrayList<Node>();
    int expanded = -1;
    boolean editNight = false;   // day/night tab when the film is split
    boolean memSplit = false;    // in-memory split flag — persisted only on save
    String memLut = null;        // in-memory lut= (bare filename) — persisted only on save; null = as loaded
    ArrayList<Node> nodesDay = new ArrayList<Node>(), nodesNight = new ArrayList<Node>();
    Button dnTabDay, dnTabNight, dnPrev;
    LinearLayout dnRow;
    boolean dnPreview = false;   // time-preview mode: render by photo score, hide config controls
    android.app.Dialog settingsDlg;   // live settings dialog (rebuilt after import)
    Spinner setSceneSpin, setLutSpin;   // comboboxes inside it
    android.widget.FrameLayout frameNodes;   // the big group box wrapping the node list
    android.widget.FrameLayout groupOps;     // the node-ops group frame
    final ArrayList<SeekBar> alphaBars = new ArrayList<SeekBar>();
    final ArrayList<Node> alphaOwners = new ArrayList<Node>();
    final ArrayList<TextView> alphaVals = new ArrayList<TextView>();
    LinearLayout addRowRef, dnPrevRow;
    SeekBar dnSlider;
    TextView dnVal;
    CheckBox dnAuto;
    float manualScore = 0f;
    CheckBox splitCbRef;
    boolean splitGuard = false;
    boolean hadStorage = true;   // storage permission state recorded at onCreate; a change while away triggers a full reload
    // pipeline clipboard (chain + params + overlay lists), paste is NOT persisted until save
    static String clipChain = null;
    static LinkedHashMap<String, Float> clipParams = new LinkedHashMap<String, Float>();
    static LinkedHashMap<String, String> clipLists = new LinkedHashMap<String, String>();

    interface HueCb { void pick(float hue); }

    /** draggable rainbow hue bar: touch to pick target hue, shows name + degrees */
    class HueBar extends View {
        HueCb cb; float hue = 0.583f;
        final String[] NAMES = {"red","cOrange","cYellow","cChartreuse","green","cTeal","cCyan","cSkyblue","blue","cViolet","cPurple","cMagenta","cRose"};
        HueBar(android.content.Context c) { super(c); }
        void setHue(float h) { hue = h; invalidate(); }
        String name() {
            int seg = (int) ((hue % 1f) * 12f + 0.5f) % 12;
            return L.s(NAMES[seg]) + " " + Math.round((hue % 1f) * 360f) + "°";
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            float h = Math.max(0f, Math.min(1f, e.getX() / Math.max(1f, getWidth())));
            hue = h; cb.pick(h); invalidate(); performClick();
            return true;
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float[] hsv = {0f, 1f, 1f};
            int steps = 48;
            for (int i = 0; i < steps; i++) {
                hsv[0] = (float) i / (float) steps * 360f;   // Color.HSVToColor takes degrees
                p.setColor(android.graphics.Color.HSVToColor(hsv));
                cv.drawRect(w * i / steps, 0, w * (i + 1) / steps, h, p);
            }
            // marker
            float mx = w * (hue % 1f);
            p.setColor(0xFFFFFFFF); p.setStrokeWidth(4f);
            cv.drawLine(mx, 0, mx, h, p);
            p.setColor(0xFF000000); p.setStrokeWidth(2f);
            cv.drawLine(mx, 0, mx, h, p);
        }
    }

    /** programmatic eye toggle: open eye (green) = enabled, slashed gray eye = hidden */
    class EyeView extends View {
        boolean open = true;
        EyeView(android.content.Context c) { super(c); }
        void setOpen(boolean o) { open = o; invalidate(); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2, cy = h / 2, ew = w * 0.38f, eh = h * 0.26f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2f, w * 0.06f));
            p.setColor(open ? 0xFF1B6F45 : 0xFF9E9E9E);
            android.graphics.Path eye = new android.graphics.Path();
            eye.moveTo(cx - ew, cy);
            eye.quadTo(cx, cy - eh * 1.6f, cx + ew, cy);
            eye.quadTo(cx, cy + eh * 1.6f, cx - ew, cy);
            eye.close();
            cv.drawPath(eye, p);
            if (open) {
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(cx, cy, Math.min(ew, eh) * 0.55f, p);
            } else {
                cv.drawLine(cx - ew * 0.9f, cy + eh * 1.2f, cx + ew * 0.9f, cy - eh * 1.2f, p);
            }
        }
    }

    // ---------- split preview ----------
    class SplitView extends View {
        Bitmap ref, adj; float div = 0.5f; int fitX, fitY, fitW, fitH;
        final Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);   // bilinear+ trilinear display scaling
        void setRef(Bitmap b) { ref = b; try { if (b != null) b.setHasMipMap(true); } catch (Throwable ig) {} invalidate(); }
        void setAdj(Bitmap b) { adj = b; try { if (b != null) b.setHasMipMap(true); } catch (Throwable ig) {} invalidate(); }
        float zoom = 1f, panX = 0f, panY = 0f;      // pinch zoom/pan, shared by BOTH sides
        float lastDist = 0f, lastX = 0f, lastY = 0f;
        float downX = 0f, downY = 0f; boolean axisSet = false, axisHoriz = false; float mvX = 0f, mvY = 0f; boolean pinched = false;   // axis lock: first axis to cross slop wins exclusively until finger-up
        final float touchSlop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
        SplitView(android.content.Context c) { super(c); }
        void setImages(Bitmap r, Bitmap a) {
            setRef(r); setAdj(a);
            if (r != null && getWidth() > 0) {   // widget height follows the photo aspect: no letterbox bands
                int h = Math.round(getWidth() * r.getHeight() / (float) r.getWidth());
                android.view.ViewGroup.LayoutParams lp = getLayoutParams();
                if (lp != null && Math.abs(lp.height - h) > 8) { lp.height = h; setLayoutParams(lp); }
            }
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (ref != null && w > 0) {   // first layout pass: re-derive height from the photo aspect
                int nh = Math.round(w * ref.getHeight() / (float) ref.getWidth());
                if (Math.abs(h - nh) > 8 && getHeight() != nh) {
                    android.view.ViewGroup.LayoutParams lp = getLayoutParams();
                    if (lp != null) { lp.height = nh; setLayoutParams(lp); }
                }
            }
        }
        Bitmap getRefBitmap() { return ref; }
        private void clampPan() {
            float mx = getWidth() * (zoom - 1) / 2f, my = getHeight() * (zoom - 1) / 2f;
            panX = Math.max(-mx, Math.min(mx, panX));
            panY = Math.max(-my, Math.min(my, panY));
            if (zoom <= 1.001f) { zoom = 1f; panX = panY = 0f; }
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int act = e.getAction() & MotionEvent.ACTION_MASK;
            if (act == MotionEvent.ACTION_DOWN) {
                lastX = e.getX(); lastY = e.getY(); lastDist = 0;
                downX = lastX; downY = lastY; axisSet = false; axisHoriz = false; mvX = lastX; mvY = lastY; pinched = false;
                if (annMode) {
                    annDragScr = new float[]{e.getX(), e.getY(), e.getX(), e.getY()};
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            }
            if (act == MotionEvent.ACTION_POINTER_DOWN) {
                if (e.getPointerCount() >= 2) {
                    float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
                    lastDist = (float) Math.sqrt(dx * dx + dy * dy);
                    lastX = (e.getX(0) + e.getX(1)) / 2f; lastY = (e.getY(0) + e.getY(1)) / 2f;
                }
                axisSet = true; axisHoriz = true;   // pinch owns both axes
                pinched = true;   // remaining-finger drags after a pinch must NOT touch the divider
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            if (act == MotionEvent.ACTION_POINTER_UP) { lastDist = 0; return true; }
            if (act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) {
                if (!annMode && !axisSet && act == MotionEvent.ACTION_MOVE) {   // axis lock at ANY zoom: H=divider, V=page scroll; single finger never pans
                    float ddx = e.getX() - downX, ddy = e.getY() - downY;
                    if (Math.abs(ddx) > touchSlop) {
                        axisSet = true; axisHoriz = true;   // horizontal wins: divider drag, vertical locked out
                        getParent().requestDisallowInterceptTouchEvent(true);
                    } else if (Math.abs(ddy) > touchSlop) {
                        axisSet = true; axisHoriz = false;  // vertical wins: page scroll, horizontal locked out
                        return false;
                    } else return true;      // within slop: keep waiting
                }
                if (e.getPointerCount() >= 2) {           // pinch: anchored at finger midpoint
                    float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
                    float d = (float) Math.sqrt(dx * dx + dy * dy);
                    float mx = (e.getX(0) + e.getX(1)) / 2f, my = (e.getY(0) + e.getY(1)) / 2f;
                    if (lastDist > 1f) {
                        float nz = Math.max(1f, Math.min(12f, zoom * (d / lastDist)));
                        float feff = nz / zoom;              // effective factor after clamp
                        float cx = getWidth() / 2f, cy = getHeight() / 2f;
                        panX = (mx - cx) * (1f - feff) + feff * panX + (mx - lastX);
                        panY = (my - cy) * (1f - feff) + feff * panY + (my - lastY);
                        zoom = nz;
                        clampPan();
                    }
                    lastDist = d; lastX = mx; lastY = my;
                } else if (annMode) {                       // annotate: single finger draws a box
                    if (annDragScr != null) { annDragScr[2] = e.getX(); annDragScr[3] = e.getY(); }
                    if (act == MotionEvent.ACTION_UP && annDragScr != null) {
                        float[] d = annDragScr; annDragScr = null;
                        float dx = Math.abs(d[2] - d[0]), dy = Math.abs(d[3] - d[1]);
                        if (dx > 40 && dy > 40) {
                            float[] a = scrToImg(Math.min(d[0], d[2]), Math.min(d[1], d[3]));
                            float[] b = scrToImg(Math.max(d[0], d[2]), Math.max(d[1], d[3]));
                            annPrompt(new float[]{a[0], a[1], b[0] - a[0], b[1] - a[1]});
                        } else {
                            float[] ip = scrToImg(d[0], d[1]);
                            annTap(ip[0], ip[1]);
                        }
                    }
                } else if (!pinched && adj != null && fitW > 0) {     // single finger: divider follows X only (axis-locked; never right after a pinch)
                    div = Math.max(0.02f, Math.min(0.98f, (e.getX() - fitX) / (float) fitW));
                }
                mvX = e.getX(); mvY = e.getY();
                invalidate();
                return true;
            }
            return true;
        }
        @Override protected void onDraw(Canvas cv) {
            if (ref == null) { Paint p = new Paint(); p.setColor(0xFF202020); cv.drawRect(0, 0, getWidth(), getHeight(), p); return; }
            float s = Math.min(getWidth() / (float) ref.getWidth(), getHeight() / (float) ref.getHeight());
            int dw = Math.round(ref.getWidth() * s), dh = Math.round(ref.getHeight() * s);
            int dx = (getWidth() - dw) / 2, dy = (getHeight() - dh) / 2;
            fitX = dx; fitY = dy; fitW = dw; fitH = dh;
            Rect dst = new Rect(dx, dy, dx + dw, dy + dh);
            int sx = dx + Math.round(dw * div);
            cv.save();                                   // left: reference under shared zoom
            cv.clipRect(0, 0, sx, getHeight());
            cv.translate(panX, panY);
            cv.scale(zoom, zoom, getWidth() / 2f, getHeight() / 2f);
            cv.drawBitmap(ref, null, dst, fp);
            cv.restore();
            if (adj != null) {                           // right: adjusted, SAME transform
                cv.save();
                cv.clipRect(sx, 0, getWidth(), getHeight());
                cv.translate(panX, panY);
                cv.scale(zoom, zoom, getWidth() / 2f, getHeight() / 2f);
                cv.drawBitmap(adj, null, dst, fp);
                cv.restore();
                Paint lp = new Paint(); lp.setColor(0xFFFFFFFF); lp.setStrokeWidth(3);
                cv.drawLine(sx, dy, sx, dy + dh, lp);
                lp.setStrokeWidth(0); lp.setAntiAlias(true);
                float cr = Math.max(14, dh / 30);
                lp.setColor(0xFF000000);   // black rim
                cv.drawCircle(sx, dy + dh / 2, cr, lp);
                lp.setColor(0xFFFFFFFF);   // white core
                cv.drawCircle(sx, dy + dh / 2, cr * 0.6f, lp);
                Paint tp = new Paint(); tp.setColor(0xFFFFFFFF); tp.setTextSize(dh / 28f); tp.setShadowLayer(3, 1, 2, 0xFF000000);
                cv.drawText(L.s("origLabel"), 8, dy + dh / 28f + 6, tp);
                String rgt = L.s("adjLabel");
                cv.drawText(rgt, getWidth() - tp.measureText(rgt) - 8, dy + dh / 28f + 6, tp);
            }
            drawAnns(cv);
        }
    }

    // ---------- annotation: coordinate mapping ----------
    float[] scrToImg(float sx, float sy) {
        float cx = split.getWidth() / 2f, cy = split.getHeight() / 2f;
        float ux = cx + (sx - cx - split.panX) / split.zoom;
        float uy = cy + (sy - cy - split.panY) / split.zoom;
        float iw = split.ref.getWidth(), ih = split.ref.getHeight();
        return new float[]{(ux - split.fitX) / split.fitW * iw, (uy - split.fitY) / split.fitH * ih};
    }
    float[] imgToScr(float ix, float iy) {
        float ux = split.fitX + ix / split.ref.getWidth() * split.fitW;
        float uy = split.fitY + iy / split.ref.getHeight() * split.fitH;
        float cx = split.getWidth() / 2f, cy = split.getHeight() / 2f;
        return new float[]{cx + split.panX + split.zoom * (ux - cx), cy + split.panY + split.zoom * (uy - cy)};
    }
    void drawAnns(Canvas cv) {
        if (split.ref == null) return;
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        bp.setStyle(Paint.Style.STROKE);
        Paint np = new Paint(); np.setShadowLayer(3, 1, 2, 0xFF000000);
        String sc = sceneTag();
        int shown = 0;
        for (int i = 0; i < annRects.size(); i++) {
            if (!annMeta.get(i)[0].equals(sc)) continue;
            float[] r = annRects.get(i);
            float[] a = imgToScr(r[0], r[1]), b = imgToScr(r[0] + r[2], r[1] + r[3]);
            bp.setColor(0xFF00E5FF); bp.setStrokeWidth(annMode ? 5 : 3);
            cv.drawRect(a[0], a[1], b[0], b[1], bp);
            np.setColor(0xFF00E5FF); np.setTextSize(Math.max(24, split.fitH / 40f));
            cv.drawText("#" + i + " " + annMeta.get(i)[2], a[0] + 6, a[1] + np.getTextSize(), np);
            shown++;
        }
        if (annMode) {
            np.setColor(0xFFFFFF00); np.setTextSize(Math.max(22, split.fitH / 45f));
            String hint = shown + " " + L.s("annHint");
            cv.drawText(hint, 12, split.fitY + np.getTextSize() + 4, np);
        }
        if (annDragScr != null) {
            bp.setColor(0xFFFFFF00); bp.setStrokeWidth(4);
            cv.drawRect(annDragScr[0], annDragScr[1], annDragScr[2], annDragScr[3], bp);
        }
    }
    void annPrompt(final float[] rect) {
        final EditText et = new EditText(this);
        et.setHint(L.s("annHintText"));
        new AlertDialog.Builder(this)
            .setTitle(String.format(Locale.US, L.s("annTitle") + "%d  (%.0f,%.0f %.0fx%.0f)", annRects.size(), rect[0], rect[1], rect[2], rect[3]))
            .setView(et)
            .setPositiveButton(L.s("btnSave"), new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int w) {
                    annRects.add(rect);
                    annMeta.add(new String[]{sceneTag(), selFilm(), et.getText().toString(),
                            new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new java.util.Date())});
                    annSave(); split.invalidate();
                }})
            .setNegativeButton(L.s("btnCancel"), null).show();
    }
    void annTap(float ix, float iy) {
        for (int i = annRects.size() - 1; i >= 0; i--) {
            if (!annMeta.get(i)[0].equals(sceneTag())) continue;
            float[] r = annRects.get(i);
            if (ix >= r[0] && ix <= r[0] + r[2] && iy >= r[1] && iy <= r[1] + r[3]) {
                final int idx = i;
                String[] m = annMeta.get(i);
                new AlertDialog.Builder(this)
                    .setTitle(L.s("annTitle") + idx)
                    .setMessage(m[1] + " / " + m[0] + "\n" + m[3] + "\n\n" + m[2] +
                        String.format(Locale.US, "\n\n(%.0f,%.0f) %.0fx%.0f", r[0], r[1], r[2], r[3]))
                    .setPositiveButton(L.s("btnDelete"), new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int w) {
                            annRects.remove(idx); annMeta.remove(idx); annSave(); split.invalidate();
                        }})
                    .setNeutralButton(L.s("btnClose"), null).show();
                return;
            }
        }
    }
    void annLoad() {
        annRects.clear(); annMeta.clear();
        try {
            File f = new File(ANN_FILE);
            if (!f.exists()) return;
            FileInputStream fi = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            fi.read(b); fi.close();
            JSONArray a = new JSONArray(new String(b, "UTF-8"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                annRects.add(new float[]{(float) o.getDouble("x"), (float) o.getDouble("y"),
                        (float) o.getDouble("w"), (float) o.getDouble("h")});
                annMeta.add(new String[]{o.optString("scene", ""), o.optString("film", ""),
                        o.optString("comment", ""), o.optString("ts", "")});
            }
        } catch (Throwable t) { MainActivity.say("annLoad " + t); }
    }
    void annSave() {
        try {
            JSONArray a = new JSONArray();
            for (int i = 0; i < annRects.size(); i++) {
                JSONObject o = new JSONObject();
                float[] r = annRects.get(i); String[] m = annMeta.get(i);
                o.put("scene", m[0]); o.put("film", m[1]); o.put("comment", m[2]); o.put("ts", m[3]);
                o.put("x", r[0]); o.put("y", r[1]); o.put("w", r[2]); o.put("h", r[3]);
                a.put(o);
            }
            FileOutputStream fo = new FileOutputStream(ANN_FILE);
            fo.write(a.toString().getBytes("UTF-8")); fo.close();
        } catch (Throwable t) { MainActivity.say("annSave " + t); }
    }

    @Override protected void onNewIntent(android.content.Intent it) {
        super.onNewIntent(it);
        if (it != null && android.content.Intent.ACTION_SEND.equals(it.getAction())) postShare(it);
    }

    @Override protected void onCreate(Bundle b) {
        if (getIntent() != null && android.content.Intent.ACTION_SEND.equals(getIntent().getAction()))
            postShare(getIntent());
        super.onCreate(b);
        Watermark.ctx = getApplicationContext();   // res/raw typefaces for the watermark cards
        Engine.appCtx = getApplicationContext();   // global render settings (grain strength)
        L.init(this);   // resolve saved/system language before any UI is built
        MainActivity.firstRunFlow(this);   // EditorActivity IS the launcher: permission + first data install
        MainActivity.permFlow(this);       // keep-alive recommendations (accessibility + battery whitelist)
        hadStorage = MainActivity.storageGranted(this);   // remember the permission state we loaded the data under
        startForegroundService(new android.content.Intent(this, HostService.class));   // engine init entry (Editor may be the launch activity)
        SpyWatcher.sync(getApplicationContext());   // resume spy watching if the flag survived
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ux.FACE);   // content column face: keeps section gaps gray while the scroll behind turns desktop-teal
        root.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(14));   // breathing room between the last group and the window bottom edge
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(0xFF008080);   // fillViewport leftover (short content on tall screens) reads as desktop, not gray dead space
        container.addView(root, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(container);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);

        LinearLayout rowTop = new LinearLayout(this);
        filmSpin = new Spinner(this);
        android.widget.FrameLayout filmSpinWrap = Ux.wrapSpinner(this, filmSpin);
        List<String> films = filmChoices();
        StdSpinnerAdapter fa = new StdSpinnerAdapter(this, films);
        applyDiv(fa, films);
        filmSpin.setAdapter(fa);
        fa.spin = filmSpin;
        filmSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { loadFilm(); updateDelBtn(); }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        Button newBtn = new Button(this); newBtn.setText("＋"); newBtn.setMinWidth(0); newBtn.setMinimumWidth(0); newBtn.setPadding(0,0,0,0); newBtn.setContentDescription(L.s("newFilm"));
        newBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showNewFilm(); }});
        delBtn = new Button(this); delBtn.setText("✕"); delBtn.setMinWidth(0); delBtn.setMinimumWidth(0); delBtn.setPadding(0,0,0,0); delBtn.setContentDescription(L.s("delFilm"));
        delBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            final String n = (String) filmSpin.getSelectedItem();
            if (n == null || n.isEmpty()) { MainActivity.say(L.s("noFilmToDelete")); return; }
            if (!"user".equals(Films.s(n, "origin", ""))) { MainActivity.say(L.s("officialFilm")); return; }   // only user films are deletable
            showDelFilm(n);
        }});
        rowTop.addView(filmSpinWrap, new LinearLayout.LayoutParams(0, -2, 1.6f));   // flush to the group's inner left edge
        rowTop.addView(newBtn, new LinearLayout.LayoutParams(0, -2, 0.45f));
        rowTop.addView(delBtn, new LinearLayout.LayoutParams(0, -2, 0.45f));
        Button saveBtn = new Button(this); saveBtn.setText("💾"); saveBtn.setMinWidth(0); saveBtn.setMinimumWidth(0); saveBtn.setPadding(0,0,0,0); saveBtn.setContentDescription(L.s("saveFilm"));
        saveBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { savePipeline(); } });
        Button resetBtn = new Button(this); resetBtn.setText("⟳"); resetBtn.setMinWidth(0); resetBtn.setMinimumWidth(0); resetBtn.setPadding(0,0,0,0); resetBtn.setContentDescription(L.s("reload"));
        resetBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { loadFilm(); } });
        rowTop.addView(saveBtn, new LinearLayout.LayoutParams(0, -2, 0.45f));
        rowTop.addView(resetBtn, new LinearLayout.LayoutParams(0, -2, 0.45f));
        LinearLayout colR = new LinearLayout(this); colR.setOrientation(LinearLayout.VERTICAL);
        sceneSpin = new Spinner(this);
        android.widget.FrameLayout sceneSpinWrap = Ux.wrapSpinner(this, sceneSpin);
        refreshSceneSpinner(null);
        sceneSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                // scene switch: outside dn-preview, auto-pick the day/night tab by the photo's score
                if (!dnPreview && Films.isSplit(selFilm() != null ? selFilm() : "")) {
                    float sc = Engine.dayNightScore(sceneFile());
                    boolean toNight = sc > 0.5f;
                    if (editNight != toNight) {
                        editNight = toNight;
                        nodes = copyNodes(editNight ? nodesNight : nodesDay);
                        buildNodeUI();
                    }
                }
                updateDnUI();
                renderPreview();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        LinearLayout rowSM = new LinearLayout(this);
        Button prevBtn = new Button(this); prevBtn.setText("◀"); prevBtn.setMinWidth(0); prevBtn.setMinimumWidth(0); prevBtn.setPadding(0,0,0,0);
        prevBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int n = sceneSpin.getAdapter().getCount();
            if (n > 0) sceneSpin.setSelection((sceneSpin.getSelectedItemPosition() - 1 + n) % n);
        }});
        rowSM.addView(sceneSpinWrap, new LinearLayout.LayoutParams(0, -2, 1f));
        Button nextBtn = new Button(this); nextBtn.setText("▶"); nextBtn.setMinWidth(0); nextBtn.setMinimumWidth(0); nextBtn.setPadding(0,0,0,0);
        nextBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int n = sceneSpin.getAdapter().getCount();
            if (n > 0) sceneSpin.setSelection((sceneSpin.getSelectedItemPosition() + 1) % n);
        }});
        colR.addView(rowSM);
        rowTop.addView(colR, new LinearLayout.LayoutParams(0, -2, 2f));
        root.addView(rowTop);

        split = new SplitView(this);
        // ◀/▶ always live on the preview: flush with its left/right edges, vertically centered (Win98 raised style kept)
        android.widget.FrameLayout splitWrap = new android.widget.FrameLayout(this);
        splitWrap.addView(split, new android.widget.FrameLayout.LayoutParams(-1, 900));
        android.widget.FrameLayout.LayoutParams pl = new android.widget.FrameLayout.LayoutParams(Ux.dp(40), Ux.dp(40), android.view.Gravity.LEFT | android.view.Gravity.CENTER_VERTICAL);
        splitWrap.addView(prevBtn, pl);
        android.widget.FrameLayout.LayoutParams pr = new android.widget.FrameLayout.LayoutParams(Ux.dp(40), Ux.dp(40), android.view.Gravity.RIGHT | android.view.Gravity.CENTER_VERTICAL);
        splitWrap.addView(nextBtn, pr);
        root.addView(splitWrap, new LinearLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView nh = new TextView(this); nh.setText(L.s("pipelineNodes")); nh.setPadding(12, 14, 12, 2);
        root.addView(nh);
        // day/night split controls: checkbox + day/night tabs + override buttons
        LinearLayout rowDN = new LinearLayout(this);
        final CheckBox splitCb = new CheckBox(this); splitCb.setText(L.s("split"));
        splitCbRef = splitCb;
        splitCb.setChecked(Films.isSplit(selFilm() != null ? selFilm() : ""));
        splitCb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                if (splitGuard) return;
                // in-memory only; persisted when Save is clicked
                memSplit = v;
                if (v) {   // seed both tabs with the current in-memory nodes
                    nodesDay = copyNodes(nodes);
                    nodesNight = copyNodes(nodes);
                    MainActivity.say(L.s("splitDone"));
                }
                editNight = false; buildNodeUI(); renderPreview();
            }
        });
        dnTabDay = new Button(this); dnTabDay.setText(L.s("tabDay")); dnTabDay.setMinWidth(0); dnTabDay.setMinimumWidth(0);
        dnTabNight = new Button(this); dnTabNight.setText(L.s("tabNight")); dnTabNight.setMinWidth(0); dnTabNight.setMinimumWidth(0);
        android.view.View.OnClickListener tab = new android.view.View.OnClickListener() { public void onClick(View v) {
            boolean toNight = (v == dnTabNight);
            if (!dnPreview && editNight == toNight) return;
            commitSlot();   // stash current nodes into their slot
            dnPreview = false;
            editNight = toNight;
            nodes = copyNodes(editNight ? nodesNight : nodesDay);
            expanded = -1; buildNodeUI(); renderPreview();
        }};
        dnPrev = new Button(this); dnPrev.setText(L.s("tabPrev")); dnPrev.setMinWidth(0); dnPrev.setMinimumWidth(0);
        dnPrev.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (dnPreview) return;
            commitSlot();
            dnPreview = true;
            syncSliderToPhoto();   // slider shows the photo-computed score on entry
            updateDnUI();
            renderPreview();
        }});
        dnTabDay.setOnClickListener(tab); dnTabNight.setOnClickListener(tab);
        rowDN.addView(splitCb, new LinearLayout.LayoutParams(0, -2, 1.2f));
        rowDN.addView(dnTabDay, new LinearLayout.LayoutParams(0, -2, 0.6f));
        rowDN.addView(dnTabNight, new LinearLayout.LayoutParams(0, -2, 0.6f));
        rowDN.addView(dnPrev, new LinearLayout.LayoutParams(0, -2, 0.7f));
        dnRow = rowDN;
        root.addView(rowDN);

        nodesBox = new LinearLayout(this); nodesBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(nodesBox);

        LinearLayout addRow = new LinearLayout(this);
        addRowRef = addRow;
        addSpin = new Spinner(this);
        android.widget.FrameLayout addSpinWrap = Ux.wrapSpinner(this, addSpin);
        addSpin.setAdapter(new StdSpinnerAdapter(this, tlTr()));
        ((StdSpinnerAdapter) addSpin.getAdapter()).spin = addSpin;
        addRow.addView(addSpinWrap, new LinearLayout.LayoutParams(0, -2, 2f));
        Button addBtn = new Button(this); addBtn.setText(L.s("addNode"));
        addBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { addNode(); }});
        addRow.addView(addBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        // time-preview score row (visible only in preview mode)
        dnPrevRow = new LinearLayout(this);
        TextView sl = new TextView(this); sl.setText(L.s("scoreLabel")); sl.setPadding(8, 22, 4, 0);
        dnPrevRow.addView(sl, new LinearLayout.LayoutParams(-2, -2));
        dnSlider = new SeekBar(this); dnSlider.setMax(1000); dnSlider.setThumb(Ux.thumb98());
        dnVal = new TextView(this); dnVal.setText("auto"); dnVal.setTypeface(Ux.seg(this)); dnVal.setLetterSpacing(0.25f); dnVal.getPaint().setFakeBoldText(true); dnVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14)); dnVal.setPadding(10, 22, 10, 0);
        dnAuto = new CheckBox(this); dnAuto.setText("Auto");
        dnAuto.setChecked(true);
        dnSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean u) {
                manualScore = v / 1000f;
                if (!dnAuto.isChecked()) dnVal.setText(String.format(Locale.US, "%.2f", manualScore));
            }
            public void onStartTrackingTouch(SeekBar s) {
                if (dnAuto.isChecked()) {   // dragging implies manual control
                    dnAuto.setChecked(false);   // listener triggers re-render
                }
            }
            public void onStopTrackingTouch(SeekBar s) { if (!dnAuto.isChecked()) renderPreview(); }
        });
        dnAuto.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                if (v) syncSliderToPhoto();
                else dnVal.setText(String.format(Locale.US, "%.2f", manualScore));
                renderPreview();
            }
        });
        dnPrevRow.addView(dnSlider, new LinearLayout.LayoutParams(0, Ux.dp(22), 1.6f));
        dnPrevRow.addView(dnVal, new LinearLayout.LayoutParams(-2, -2));
        dnPrevRow.addView(dnAuto, new LinearLayout.LayoutParams(-2, -2));
        root.addView(dnPrevRow);
        dnPrevRow.setVisibility(android.view.View.GONE);

        Button copyBtn = new Button(this); copyBtn.setText(L.s("copyCfg"));
        copyBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            commitSlot();
            clipChain = chainStr();
            clipParams = new LinkedHashMap<String, Float>(allParams());
            clipLists = new LinkedHashMap<String, String>();
            for (Node nd2 : nodes) if (nd2.type.equals("overlay")) clipLists.put(nd2.type + "@" + nd2.id, nd2.list);
            MainActivity.say(L.s("copied") + nodes.size() + L.s("nodesSuffix"));
        }});
        addRow.addView(copyBtn, new LinearLayout.LayoutParams(0, -2, 0.8f));
        Button pasteBtn = new Button(this); pasteBtn.setText(L.s("pasteCfg"));
        pasteBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (clipChain == null) { MainActivity.say(L.s("clipEmpty")); return; }
            nodes = parseClipboard();
            expanded = -1; buildNodeUI(); renderPreview();
            MainActivity.say(L.s("pasted"));
        }});
        addRow.addView(pasteBtn, new LinearLayout.LayoutParams(0, -2, 0.8f));
        root.addView(addRow);

        // (render group removed: save/reload moved into Film & Scene; preview is automatic)
        // (usage hint removed per user request)
        // ---- win98 chrome: navy title bar, etched group boxes, status bar ----
        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setBackgroundColor(Ux.NAVY);
        titleBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        titleBar.setPadding(Ux.dp(8), Ux.dp(0), 0, Ux.dp(0));   // tight bar: height comes from the 38dp buttons; 1 cell = bevel line = 2dp
        android.widget.ImageView appIcon = new android.widget.ImageView(this);
        appIcon.setImageResource(R.drawable.ic_launcher);
        android.widget.LinearLayout.LayoutParams ilp = new android.widget.LinearLayout.LayoutParams(Ux.dp(26), Ux.dp(26));
        ilp.rightMargin = Ux.dp(6);
        titleBar.addView(appIcon, ilp);
        TextView appTitle = new TextView(this);
        appTitle.setText("OPENFILM6K");
        appTitle.setTextColor(0xFFFFFFFF);
        appTitle.setTypeface(Ux.seg14(this));   // 14-seg: real uppercase letterforms (7-seg letters look lowercase)
        appTitle.setLetterSpacing(0.25f);
        appTitle.getPaint().setFakeBoldText(true);
        appTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        titleBar.addView(appTitle, new LinearLayout.LayoutParams(0, -2, 1f));
// luma mode: drawn L badge icon — leftmost of the mode buttons, 38dp wide like settings, manual trigger only
        LinearLayout lumaBtn = new LinearLayout(this);
        lumaBtn.setOrientation(LinearLayout.HORIZONTAL);
        lumaBtn.setBackground(Ux.buttonDrawable());
        lumaBtn.setGravity(android.view.Gravity.CENTER);
        lumaBtn.setContentDescription(L.s("lumaMode"));
        android.widget.ImageView lumaIco = new android.widget.ImageView(this);
        lumaIco.setImageDrawable(Ux.lumaIcon98(this));
        lumaBtn.addView(lumaIco, new android.widget.LinearLayout.LayoutParams(-2, -2));
        lumaBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showLuma(); }});
        android.widget.LinearLayout.LayoutParams lumalp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38));
        lumalp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        titleBar.addView(lumaBtn, lumalp);
                // rewind mode: PS135 sync; the checkbox toggles rewind_on, the rest opens the config dialog
        LinearLayout rewindBtn = new LinearLayout(this);
        rewindBtn.setOrientation(LinearLayout.HORIZONTAL);
        rewindBtn.setBackground(Ux.buttonDrawable());
        rewindBtn.setGravity(android.view.Gravity.CENTER);
        rewindBtn.setPadding(Ux.dp(8), 0, Ux.dp(8), 0);
        rewindBtn.setContentDescription(L.s("rewindMode"));
        rewindChkView = new android.widget.ImageView(this);
        refreshRewindBtn();
        rewindChkView.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
            boolean nv = !pf.getBoolean("rewind_on", false);
            pf.edit().putBoolean("rewind_on", nv).commit();
            refreshRewindBtn();
            RewindSync.sync(getApplicationContext());
        }});
        rewindBtn.addView(rewindChkView);
        TextView rewindIco = new TextView(this);
        rewindIco.setText("\uD83C\uDF9E\uFE0F");   // 🎞️
        rewindIco.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(19));
        rewindIco.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams rewindilp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        rewindilp.leftMargin = Ux.dp(3);
        rewindBtn.addView(rewindIco, rewindilp);
        rewindBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showRewind(); }});
        android.widget.LinearLayout.LayoutParams rewindlp = new android.widget.LinearLayout.LayoutParams(-2, Ux.dp(38));
        rewindlp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        rewindlp.leftMargin = Ux.dp(0.5f);
        titleBar.addView(rewindBtn, rewindlp);
        // ftp mode: same compound button as spy mode, placed to its LEFT; no permission gate
        LinearLayout ftpBtn = new LinearLayout(this);
        ftpBtn.setOrientation(LinearLayout.HORIZONTAL);
        ftpBtn.setBackground(Ux.buttonDrawable());
        ftpBtn.setGravity(android.view.Gravity.CENTER);
        ftpBtn.setPadding(Ux.dp(8), 0, Ux.dp(8), 0);
        ftpBtn.setContentDescription(L.s("ftpMode"));
        ftpChkView = new android.widget.ImageView(this);
        refreshFtpBtn();
        ftpChkView.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
            boolean nv = !pf.getBoolean("ftp_on", false);
            pf.edit().putBoolean("ftp_on", nv).commit();
            refreshFtpBtn();
            FtpServer.sync(getApplicationContext());
        }});
        ftpBtn.addView(ftpChkView);
        TextView ftpIco = new TextView(this);
        ftpIco.setText("\uD83D\uDCE1\uFE0F");   // 📡
        ftpIco.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(19));
        ftpIco.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams ftpilp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        ftpilp.leftMargin = Ux.dp(4);
        ftpBtn.addView(ftpIco, ftpilp);
        ftpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showFtp(); }});
        android.widget.LinearLayout.LayoutParams ftplp = new android.widget.LinearLayout.LayoutParams(-2, Ux.dp(38));
        ftplp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        ftplp.leftMargin = Ux.dp(0.5f);
        titleBar.addView(ftpBtn, ftplp);
        // spy mode: [win98 checkbox | spy glyph] compound button; checkbox mirrors prefs spy_on, dialog owns toggling
        LinearLayout spyBtn = new LinearLayout(this);
        spyBtn.setOrientation(LinearLayout.HORIZONTAL);
        spyBtn.setBackground(Ux.buttonDrawable());
        spyBtn.setGravity(android.view.Gravity.CENTER);
        spyBtn.setPadding(Ux.dp(8), 0, Ux.dp(8), 0);
        spyBtn.setContentDescription(L.s("spyMode"));
        spyChkView = new android.widget.ImageView(this);
        refreshSpyBtn();   // granted -> checkbox, not granted -> warning icon
        spyChkView.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {   // checkbox half toggles in place; the rest opens the dialog
            if (!MainActivity.storageGranted(EditorActivity.this)) { MainActivity.requestStorage(EditorActivity.this); return; }   // no storage yet: ask for it
            android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
            boolean nv = !pf.getBoolean("spy_on", false);
            pf.edit().putBoolean("spy_on", nv).commit();
            refreshSpyBtn();
            SpyWatcher.sync(getApplicationContext());
        }});
        spyBtn.addView(spyChkView);
        TextView spyIco = new TextView(this);
        spyIco.setText("\uD83D\uDD75\uFE0F");   // 🕵️ detective emoji (replaced the hand-drawn pixel glyph per user)
        spyIco.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(19));
        spyIco.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams spyilp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        spyilp.leftMargin = Ux.dp(4);
        spyBtn.addView(spyIco, spyilp);
        spyBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showSpy(); }});
        android.widget.LinearLayout.LayoutParams spylp = new android.widget.LinearLayout.LayoutParams(-2, Ux.dp(38));
        spylp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        spylp.leftMargin = Ux.dp(0.5f);
        titleBar.addView(spyBtn, spylp);
        // custom watermark (card) editor: full-screen template composer
        Button wmBtn = new Button(this);
        wmBtn.setText("\uD83D\uDDBC\uFE0F");   // 🖼️
        wmBtn.setPadding(0, 0, 0, 0);
        wmBtn.setMinWidth(0); wmBtn.setMinimumWidth(0);
        wmBtn.setContentDescription("Watermark template editor");
        wmBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new android.content.Intent(EditorActivity.this, WatermarkActivity.class)); }
            catch (Throwable e) { MainActivity.say("watermark: " + e); }
        }});
        android.widget.LinearLayout.LayoutParams wmlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38));
        wmlp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        wmlp.leftMargin = Ux.dp(0.5f);
        titleBar.addView(wmBtn, wmlp);
        Button setBtn = new Button(this); setBtn.setText("⚙️"); setBtn.setPadding(0, 0, 0, 0); setBtn.setContentDescription(L.s("settings"));
        setBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showSettings(); }});
        android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38));
        slp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        slp.leftMargin = Ux.dp(0.5f);
        titleBar.addView(setBtn, slp);
        Button closeBtn = new Button(this); closeBtn.setText("✕"); closeBtn.setMinWidth(0); closeBtn.setMinimumWidth(0); closeBtn.setPadding(0, 0, Ux.dp(6), Ux.dp(6));   // center on the inset bevel body
        closeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); }});
        android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38));
        clp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT;
        clp.leftMargin = Ux.dp(6);   // same inter-button gap as spy|settings
        titleBar.addView(closeBtn, clp);
        root.addView(titleBar, 0, new LinearLayout.LayoutParams(-1, -2));

        java.util.ArrayList<LinearLayout> gBoxes = new java.util.ArrayList<LinearLayout>();
        String[] glabels = {L.s("groupFilm"), L.s("groupDN"), L.s("groupNodes")};
        LinearLayout[] groups = {rowTop, rowDN, addRow};
        for (int gi = 0; gi < groups.length; gi++) {
            LinearLayout g = new LinearLayout(this);
            g.setOrientation(LinearLayout.VERTICAL);
            g.setBackground(new Ux.Etched());
            int pad = Ux.dp(8);
            g.setPadding(pad, Ux.dp(10), pad, pad);
            gBoxes.add(g);
        }
        // day/night group also hosts the preview-mode score row
        int dnIdx = 1;
        LinearLayout dnGroup = gBoxes.get(dnIdx);
        int prevIdx = root.indexOfChild(dnPrevRow);
        root.removeView(dnPrevRow);
        dnGroup.addView(dnPrevRow, new LinearLayout.LayoutParams(-1, -2));
        ((LinearLayout.LayoutParams) dnPrevRow.getLayoutParams()).topMargin = Ux.dp(6);
        for (int gi = 0; gi < groups.length; gi++) {
            TextView lab = new TextView(this);
            lab.setText(glabels[gi]);
            Ux.styleHeader(lab);
            android.widget.FrameLayout fl2 = new android.widget.FrameLayout(this);
            fl2.setClipChildren(false);   // the label rises half a glyph above the frame — keep it unclipped
            fl2.addView(gBoxes.get(gi), new android.widget.FrameLayout.LayoutParams(-1, -2));
            android.widget.FrameLayout.LayoutParams llp = new android.widget.FrameLayout.LayoutParams(-2, -2);
            llp.leftMargin = Ux.dp(10); llp.topMargin = -Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());   // rise half a glyph above the frame
            fl2.addView(lab, llp);
            int idx = root.indexOfChild(groups[gi]);
            root.removeView(groups[gi]);
            gBoxes.get(gi).addView(groups[gi], new LinearLayout.LayoutParams(-1, -2));
            root.addView(fl2, idx, new LinearLayout.LayoutParams(-1, -2));
            ((LinearLayout.LayoutParams) fl2.getLayoutParams()).topMargin = Ux.dp(8);
            root.setClipChildren(false);
            scroll.setClipChildren(false);
            if (gi == 2) groupOps = fl2;   // node-ops frame — hidden during day/night preview
        }

        {   // the whole node list lives in one big group box, label riding the frame
            LinearLayout gN = new LinearLayout(this); gN.setOrientation(LinearLayout.VERTICAL);
            gN.setBackground(new Ux.Etched());
            gN.setPadding(Ux.dp(8), Ux.dp(10), Ux.dp(8), Ux.dp(8));
            root.removeView(nodesBox);
            gN.addView(nodesBox, new LinearLayout.LayoutParams(-1, -2));
            Ux.styleHeader(nh);
            root.removeView(nh);   // nh still sits on root from its creation — detach before mounting on the frame
            android.widget.FrameLayout flN = new android.widget.FrameLayout(this);
            flN.setClipChildren(false);
            frameNodes = flN;
            flN.addView(gN, new android.widget.FrameLayout.LayoutParams(-1, -2));
            android.widget.FrameLayout.LayoutParams nl2 = new android.widget.FrameLayout.LayoutParams(-2, -2);
            nl2.leftMargin = Ux.dp(10);
            nl2.topMargin = -Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
            flN.addView(nh, nl2);
            root.addView(flN, root.indexOfChild(nodesBox), new LinearLayout.LayoutParams(-1, -2));
            ((LinearLayout.LayoutParams) flN.getLayoutParams()).topMargin = Ux.dp(8);
        }


        // ---- strict metrics pass: one control height, aligned labels, even section rhythm ----
        LinearLayout[] rows = {rowTop, rowSM, rowDN, addRow, dnPrevRow};
        int[] rowTopM = {0, 10, 0, 0, 6};   // group-leading rows sit flush in the box padding; nested rows keep their gap
        for (int ri = 0; ri < rows.length; ri++) {
            LinearLayout r = rows[ri];
            LinearLayout.LayoutParams rp = (LinearLayout.LayoutParams) r.getLayoutParams();
            rp.topMargin = Ux.dp(rowTopM[ri]);
            rp.bottomMargin = 0;
            r.setLayoutParams(rp);
            for (int i = 0; i < r.getChildCount(); i++) {
                View c = r.getChildAt(i);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
                lp.height = Ux.dp(44);   // every control one height
                c.setLayoutParams(lp);
                if (c instanceof TextView && !(c instanceof Button)) {   // field labels: fixed column
                    lp.width = Ux.dp(56);
                    Ux.styleLabel((TextView) c);
                }
            }
        }
        rowSM.setLayoutParams(new LinearLayout.LayoutParams(-1, Ux.dp(44)));   // nested scene row: fixed height
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, -1, 2f);
        clp2.leftMargin = Ux.dp(10);                                            // gap after the film delete X
        colR.setLayoutParams(clp2);
        for (int i = 0; i < rowSM.getChildCount(); i++) {                       // children fill the row
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rowSM.getChildAt(i).getLayoutParams();
            lp.height = -1;
            rowSM.getChildAt(i).setLayoutParams(lp);
        }

        {   // section header + nodes area rhythm
            LinearLayout.LayoutParams np = (LinearLayout.LayoutParams) nodesBox.getLayoutParams();
            np.topMargin = Ux.dp(6); nodesBox.setLayoutParams(np);
            android.view.ViewGroup.MarginLayoutParams sp2 = (android.view.ViewGroup.MarginLayoutParams) split.getLayoutParams();
            sp2.topMargin = Ux.dp(8); sp2.bottomMargin = Ux.dp(2); split.setLayoutParams(sp2);
        }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(Ux.NAVY);   // system status bar matches the app title bar: navy, white icons
        android.view.View dcv = getWindow().getDecorView();
        dcv.setSystemUiVisibility(dcv.getSystemUiVisibility() & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        getWindow().setNavigationBarColor(Ux.FACE);
        scroll.setBackgroundColor(Ux.FACE);
        Ux.themeTree(scroll);
        appTitle.setTextColor(0xFFFFFFFF);   // re-apply after theming (themeTree forces TXT on every TextView)
        appTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY + 2));
        appTitle.getPaint().setFakeBoldText(true);
        // window bottom edge (shadow side only, 2dp per line) + full-bleed teal "desktop"
        LinearLayout edge = new LinearLayout(this);
        edge.setOrientation(LinearLayout.VERTICAL);
        View e1 = new View(this); e1.setBackgroundColor(Ux.SH);
        View e2 = new View(this); e2.setBackgroundColor(Ux.DK);
        edge.addView(e1, new LinearLayout.LayoutParams(-1, Ux.dp(2)));
        edge.addView(e2, new LinearLayout.LayoutParams(-1, Ux.dp(2)));
        container.addView(edge, new LinearLayout.LayoutParams(-1, Ux.dp(4)));
        // desktop area: an app icon with its label, like a win98 desktop shortcut at the top-left
        LinearLayout desktop = new LinearLayout(this);
        desktop.setOrientation(LinearLayout.HORIZONTAL);
        desktop.setGravity(android.view.Gravity.CENTER_VERTICAL);   // shortcut block vertically centered on the desktop
        desktop.setPadding(Ux.dp(14) + Ux.dp(16), Ux.dp(10), Ux.dp(12), Ux.dp(10));   // +half-icon shift for the shortcut
        desktop.setBackgroundColor(0xFF008080);   // classic win98 desktop teal
        LinearLayout shortcut = new LinearLayout(this);   // icon + label block, like a desktop shortcut
        shortcut.setOrientation(LinearLayout.VERTICAL);
        shortcut.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        android.widget.ImageView di = new android.widget.ImageView(this);
        di.setImageResource(R.drawable.ic_launcher);
        shortcut.addView(di, new LinearLayout.LayoutParams(Ux.dp(32) * 2, Ux.dp(32) * 2));   // icon 2/3 as well
        android.widget.TextView dlabel = new android.widget.TextView(this);
        dlabel.setText("OpenFilm6K");
        dlabel.setTextColor(0xFFFFFFFF);
        dlabel.getPaint().setFakeBoldText(true);
        dlabel.setShadowLayer(4, 2, 2, 0xE6000000);   // same drop shadow as the info lines
        dlabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(12 * 4 / 3));   // 2/3 again (of 24sp)
        dlabel.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        android.widget.LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-2, -2);
        dlp.topMargin = Ux.dp(4);
        dlp.gravity = android.view.Gravity.CENTER_HORIZONTAL;   // keep label centered under the icon
        shortcut.addView(dlabel, dlp);

        desktop.addView(shortcut, new LinearLayout.LayoutParams(-2, -2));
        // right side: app intro + author info
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(Ux.dp(16), Ux.dp(6), Ux.dp(10), 0);
        CharSequence[] texts = {
            L.s("aboutTitle"),
            L.s("aboutDesc"),
        };
        int[] cols = {0xFFFFFFFF, 0xFFDDEEEE};
        for (int i2 = 0; i2 < 2; i2++) {
            android.widget.TextView tv = new android.widget.TextView(this);
            tv.setText(texts[i2]);
            tv.setTextColor(cols[i2]);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(i2 == 0 ? 15 : 13));
            if (i2 == 1) tv.setLineSpacing(Ux.dp(2), 1f);
            if (i2 == 0) tv.getPaint().setFakeBoldText(true);
            tv.setShadowLayer(4, 2, 2, 0xE6000000);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-2, -2);
            lp2.topMargin = Ux.dp(i2 == 0 ? 0 : 6);
            info.addView(tv, lp2);
        }
        // author + links share one line
        LinearLayout authorLine = new LinearLayout(this);
        authorLine.setOrientation(LinearLayout.HORIZONTAL);
        authorLine.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.TextView au = new android.widget.TextView(this);
        au.setText(L.s("authorLabel") + "NekoV");
        au.setTextColor(0xFFE8E8E8); au.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        au.setShadowLayer(4, 2, 2, 0xE6000000);
        authorLine.addView(au, new LinearLayout.LayoutParams(-2, -2));
        android.text.SpannableString em = new android.text.SpannableString("phaseneko@gmail.com");
        em.setSpan(new android.text.style.UnderlineSpan(), 0, em.length(), 0);
        android.widget.TextView t4 = new android.widget.TextView(this);
        t4.setText(em); t4.setTextColor(0xFF7FA8FF);
        t4.getPaint().setUnderlineText(true);
        t4.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        t4.setShadowLayer(4, 2, 2, 0xE6000000);
        android.widget.LinearLayout.LayoutParams t4p = new android.widget.LinearLayout.LayoutParams(-2, -2);
        t4p.leftMargin = Ux.dp(16);
        authorLine.addView(t4, t4p);
        android.text.SpannableString gh = new android.text.SpannableString("github.com/phaseneko/OpenFilm6K");
        gh.setSpan(new android.text.style.UnderlineSpan(), 0, gh.length(), 0);
        android.widget.TextView t5 = new android.widget.TextView(this);
        t5.setText(gh); t5.setTextColor(0xFF7FA8FF);
        t5.getPaint().setUnderlineText(true);
        t5.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        t5.setShadowLayer(4, 2, 2, 0xE6000000);
        android.widget.LinearLayout.LayoutParams t5p = new android.widget.LinearLayout.LayoutParams(-2, -2);
        t5p.leftMargin = Ux.dp(16);
        authorLine.addView(t5, t5p);
        android.widget.LinearLayout.LayoutParams alp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        alp.topMargin = Ux.dp(16);
        info.addView(authorLine, alp);
        // open-source licenses link: hyperlink style, on the line below the author line
        android.widget.TextView licLink = new android.widget.TextView(this);
        licLink.setText(L.s("licensesEntry"));
        licLink.setTextColor(0xFF7FA8FF);
        licLink.getPaint().setUnderlineText(true);
        licLink.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        licLink.setShadowLayer(4, 2, 2, 0xE6000000);
        licLink.setClickable(true);
        licLink.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new android.content.Intent(EditorActivity.this, LicensesActivity.class));
        }});
        android.widget.LinearLayout.LayoutParams licp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        licp.topMargin = Ux.dp(6);
        info.addView(licLink, licp);
        android.widget.LinearLayout.LayoutParams infop = new LinearLayout.LayoutParams(0, -2, 1f);
        infop.leftMargin = Ux.dp(20);
        infop.gravity = android.view.Gravity.BOTTOM;
        // author-line bottom == icon-label bottom: label sits (desktop - shortcut)/2 above the bottom edge
        infop.bottomMargin = Ux.dp(46);   // calibrated on-screen: author line baseline == icon label baseline
        desktop.addView(info, infop);
        desktop.setMinimumHeight(Ux.dp(38) * 5);   // designed desktop floor; wrap-height lets the author line fully fit (fixed 190dp clipped it on both devices)
        container.addView(desktop, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);
        annLoad();
    }

    // ---------- node helpers ----------
    private int typeIdx(String t) { for (int i = 0; i < TYPES.length; i++) if (TYPES[i].equals(t)) return i; return -1; }

    /** PSPEC is ordered by the N_* engine enum, where the removed overlay still occupies slot 6
     *  and hue lives at 7 — unlike TYPES, which has no overlay. */
    private int pspecIdx(String t) { return t.equals("hue") ? 7 : typeIdx(t); }

    /** spinner adapter with the unified body font size inside and out */
    static final String DIV = "\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500";   // dropdown divider sentinel row

    static class StdSpinnerAdapter extends ArrayAdapter<String> {
        android.widget.Spinner spin;   // owner, for the selected-position highlight
        java.util.HashSet<Integer> div = new java.util.HashSet<Integer>();   // divider row positions
        String label(String s) { return s; }   // display-only transform (items stay the data keys)
        StdSpinnerAdapter(android.content.Context c, java.util.List<String> items) { super(c, android.R.layout.simple_spinner_item, items); }
        StdSpinnerAdapter(android.content.Context c, String[] items) { super(c, android.R.layout.simple_spinner_item, items); }
        private TextView fix(TextView v) { v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY)); v.setTextColor(Ux.TXT); return v; }
        @Override public boolean isEnabled(int pos) { return !div.contains(pos); }
        @Override public View getView(int pos, View cv, android.view.ViewGroup pg) {
            if (div.contains(pos)) { TextView t = new TextView(pg.getContext()); t.setVisibility(View.INVISIBLE); return t; }
            TextView v = fix((TextView) super.getView(pos, null, pg));   // never recycle: divider rows poison TextView convertViews
            v.setText(label(getItem(pos)));
            return v;
        }
        @Override public View getDropDownView(int pos, View cv, android.view.ViewGroup pg) {
            if (div.contains(pos)) {   // win98 menu separator: 1px dark over 1px light etched line
                android.content.Context c = pg.getContext();
                LinearLayout l = new LinearLayout(c);
                l.setOrientation(LinearLayout.VERTICAL);
                l.setPadding(0, Ux.dp(4), 0, Ux.dp(4));
                View a = new View(c); a.setLayoutParams(new LinearLayout.LayoutParams(-1, Ux.dp(1)));
                a.setBackgroundColor(0xFF808080);
                View b = new View(c); b.setLayoutParams(new LinearLayout.LayoutParams(-1, Ux.dp(1)));
                b.setBackgroundColor(0xFFFFFFFF);
                l.addView(a); l.addView(b);
                return l;
            }
            TextView v = fix((TextView) super.getView(pos, null, pg));   // fresh row: a recycled divider LinearLayout breaks the TextView cast
            v.setText(label(getItem(pos)));
            v.setPadding(Ux.dp(10), Ux.dp(12), Ux.dp(10), Ux.dp(12));   // roomier rows
            int selPos = spin == null ? -1 : spin.getSelectedItemPosition();
            boolean sel = (pos == selPos);
            if (sel) {   // current selection: solid navy, white text
                v.setBackgroundColor(Ux.NAVY);
                v.setTextColor(android.graphics.Color.WHITE);
            } else {     // pressed flashes navy too (was the stock gray highlight)
                android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
                bg.addState(new int[]{android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(Ux.NAVY));
                bg.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                v.setBackground(bg);
                v.setTextColor(new android.content.res.ColorStateList(
                        new int[][]{{android.R.attr.state_pressed}, {}},
                        new int[]{android.graphics.Color.WHITE, Ux.TXT}));
            }
            return v;
        }
    }

    static class CompactSpinnerAdapter extends StdSpinnerAdapter {
        CompactSpinnerAdapter(android.content.Context c, java.util.List<String> items) { super(c, items); }
        @Override public View getView(int pos, View cv, android.view.ViewGroup pg) {
            TextView v = (TextView) super.getView(pos, cv, pg);
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 2));
            return v;
        }
        @Override public View getDropDownView(int pos, View cv, android.view.ViewGroup pg) {
            View v = super.getDropDownView(pos, cv, pg);
            if (v instanceof TextView) ((TextView) v).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
            return v;
        }
    }

    /** ✕ delete button: disabled + dimmed unless the selected film is user-created */
    private void updateDelBtn() {
        if (delBtn == null) return;
        String f = selFilm();
        boolean user = f != null && "user".equals(Films.s(f, "origin", ""));
        delBtn.setEnabled(user);
        delBtn.setAlpha(user ? 1f : 0.38f);
    }

    /** film dropdown entries: user-made films first, then an un-selectable divider, then the built-ins */
    private java.util.List<String> filmChoices() {
        java.util.List<String> user = new java.util.ArrayList<String>(), off = new java.util.ArrayList<String>();
        for (String f : Films.list()) {
            if (f.startsWith("EDITTMP") || f.equals("TEST0") || f.equals("G2TEST")) continue;
            if ("user".equals(Films.s(f, "origin", ""))) user.add(f); else off.add(f);
        }
        java.util.List<String> out = new java.util.ArrayList<String>(user);
        if (!user.isEmpty() && !off.isEmpty()) out.add(DIV);
        out.addAll(off);
        return out;
    }

    private void applyDiv(StdSpinnerAdapter a, java.util.List<String> l) {
        for (int i = 0; i < l.size(); i++) if (DIV.equals(l.get(i))) a.div.add(i);
    }

    private void rebuildFilmSpinner(String select) {
        java.util.List<String> fs2 = filmChoices();
        StdSpinnerAdapter fa2 = new StdSpinnerAdapter(this, fs2);
        applyDiv(fa2, fs2);
        filmSpin.setAdapter(fa2);
        fa2.spin = filmSpin;
        if (select != null) for (int i = 0; i < fs2.size(); i++) if (fs2.get(i).equals(select)) { filmSpin.setSelection(i); break; }
        else if (!fs2.isEmpty()) filmSpin.setSelection(0);
        updateDelBtn();
    }

    /** sync the score slider + label to the current photo's EXIF-computed day/night value */
    private void syncSliderToPhoto() {
        float sc = Engine.dayNightScore(sceneFile());
        manualScore = sc;
        dnSlider.setProgress(Math.round(sc * 1000f));
        dnVal.setText(String.format(Locale.US, "%.2f", sc));
    }

    /** day/night tab + preview button appearance and config-area visibility */
    private void updateDnUI() {
        boolean split = memSplit;
        if (dnTabDay == null) return;
        // radio-tab look: the active side is pressed IN, the inactive side stays raised (no alpha dimming)
        int tabVis = split ? android.view.View.VISIBLE : android.view.View.GONE;   // day/night controls only exist while split is on
        dnTabDay.setVisibility(tabVis);
        dnTabNight.setVisibility(tabVis);
        dnPrev.setVisibility(tabVis);
        boolean daySel = split && !dnPreview && !editNight;
        boolean nightSel = split && !dnPreview && editNight;
        boolean prevSel = split && dnPreview;
        dnTabDay.setAlpha(1f);
        dnTabNight.setAlpha(1f);
        dnPrev.setAlpha(1f);
        dnTabDay.setBackground(daySel ? Ux.sunkenWhite() : Ux.raised());
        dnTabNight.setBackground(nightSel ? Ux.sunkenWhite() : Ux.raised());
        dnPrev.setBackground(prevSel ? Ux.sunkenWhite() : Ux.raised());
        int vis = (split && dnPreview) ? android.view.View.GONE : android.view.View.VISIBLE;
        if (frameNodes != null) frameNodes.setVisibility(vis);   // hide the whole node group (frame + label), not just the list
        nodesBox.setVisibility(vis);
        if (addRowRef != null) addRowRef.setVisibility(vis);
        if (groupOps != null) groupOps.setVisibility(vis);   // hide the whole node-ops frame, label included
        if (dnPrevRow != null) dnPrevRow.setVisibility((split && dnPreview) ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private static ArrayList<Node> copyNodes(ArrayList<Node> src) {
        ArrayList<Node> out = new ArrayList<Node>();
        for (Node n : src) {
            Node c = new Node(); c.type = n.type; c.id = n.id; c.list = n.list; c.file = n.file;
            c.p.putAll(n.p);
            out.add(c);
        }
        return out;
    }

    private void commitSlot() {
        if (memSplit) {
            if (editNight) nodesNight = copyNodes(nodes);
            else nodesDay = copyNodes(nodes);
        }
    }

    private void loadFilm() {
        String f0 = selFilm();
        if (f0 == null) return;
        memSplit = Films.isSplit(f0);
        memLut = Films.s(f0, "lut", null);   // reload (⟳) re-reads the stored value, discarding unsaved picks
        if (!memSplit) dnPreview = false;   // day/night preview is meaningless (and would stage empty chains) on a non-split film
        if (splitCbRef != null) { splitGuard = true; splitCbRef.setChecked(memSplit); splitGuard = false; }
        updateDnUI();   // keep the day/night buttons in step with the reloaded split state
        nodesDay = new ArrayList<Node>(); nodesNight = new ArrayList<Node>();
        String film = editKey();
        nodes.clear(); expanded = -1;
        LinkedHashMap<String, Integer> seq = new LinkedHashMap<String, Integer>();
        for (String step : Films.s(film, "chain", "lut,grade,glow,grain,vig").split(",")) {
            step = step.trim();
            if (step.isEmpty()) continue;
            String[] pr = step.split(":", 2);
            String ty = pr[0], id = pr.length > 1 ? pr[1] : "";
            if (typeIdx(ty) < 0) continue;
            int n = seq.containsKey(ty) ? seq.get(ty) + 1 : 1; seq.put(ty, n);
            if (id.isEmpty()) id = String.valueOf(n);
            Node nd = new Node(); nd.type = ty; nd.id = id;
            if (ty.equals("overlay")) nd.list = Films.s(film, ty + "@" + id + ".list", "");
            if (ty.equals("lut")) {
                String pf = Films.props(film).getProperty("lut@" + id + ".file", "").trim();
                nd.file = pf.isEmpty() ? null : pf;
            }
            nd.p.put("enable", Films.f(film, ty + "@" + id + ".enable", 1f));
            nd.p.put("alpha", strengthOf(film, ty, id));
            for (String[] sp : PSPEC[pspecIdx(ty)]) {
                float v = Films.f(film, ty + "@" + id + "." + sp[0], Float.NaN);
                nd.p.put(sp[0], Float.isNaN(v) ? Films.f(film, ty + "." + sp[0], Float.parseFloat(sp[4])) : v);
            }
            nodes.add(nd);
        }
        if (memSplit) {
            nodesDay = parsePipeline(f0 + ".day");
            nodesNight = parsePipeline(f0 + ".night");
            nodes = copyNodes(editNight ? nodesNight : nodesDay);
        }
        buildNodeUI();
        renderPreview();
    }

    /** strength alpha with legacy inheritance: saved amount/on was the operative strength, legacy wins;
     *  alpha applies for new-style saves. (lut:on glow:amount grain:amount/50 vig/overlay:amount) */
    static float strengthOf(String film, String ty, String nid) {
        String lk = ty.equals("lut") ? "on" : (ty.equals("sharp") ? null : "amount");   // sharp amount is bipolar — never folded into α
        float sc = ty.equals("grain") ? 1f / 50f : 1f;
        float v = Float.NaN;
        if (lk != null) {
            v = Films.f(film, ty + "@" + nid + "." + lk, Float.NaN);
            if (Float.isNaN(v)) v = Films.f(film, ty + "." + lk, Float.NaN);
            if (!Float.isNaN(v)) return Math.max(0f, Math.min(1f, v * sc));
        }
        float a = Films.f(film, ty + "@" + nid + ".alpha", Float.NaN);
        if (Float.isNaN(a)) a = Films.f(film, ty + ".alpha", Float.NaN);
        return Float.isNaN(a) ? 1f : a;
    }

    private ArrayList<Node> parseClipboard() {
        ArrayList<Node> out = new ArrayList<Node>();
        LinkedHashMap<String, Integer> seq = new LinkedHashMap<String, Integer>();
        for (String step : clipChain.split(",")) {
            step = step.trim();
            if (step.isEmpty()) continue;
            String[] pr = step.split(":", 2);
            String ty = pr[0], id = pr.length > 1 ? pr[1] : "";
            if (typeIdx(ty) < 0) continue;
            int n = seq.containsKey(ty) ? seq.get(ty) + 1 : 1; seq.put(ty, n);
            if (id.isEmpty()) id = String.valueOf(n);
            Node nd = new Node(); nd.type = ty; nd.id = id;
            nd.p.put("enable", clipParam(ty, id, "enable", 1f));
            float ca = clipParam(ty, id, "alpha", Float.NaN);
            if (Float.isNaN(ca) && !ty.equals("sharp")) {   // sharp amount is bipolar — default α to 1
                String lk = ty.equals("lut") ? "on" : "amount";
                ca = clipParam(ty, id, lk, ty.equals("grain") ? 25f / 50f : 1f);
            }
            if (Float.isNaN(ca)) ca = 1f;
            nd.p.put("alpha", Math.max(0f, Math.min(1f, ca)));
            if (ty.equals("overlay")) nd.list = clipLists.containsKey(ty + "@" + id) ? clipLists.get(ty + "@" + id) : "";
            for (String[] sp : PSPEC[pspecIdx(ty)]) nd.p.put(sp[0], clipParam(ty, id, sp[0], Float.parseFloat(sp[4])));
            out.add(nd);
        }
        return out;
    }

    private float clipParam(String ty, String id, String k, float def) {
        Float v = clipParams.get(ty + "@" + id + "." + k);
        if (v != null) return v;
        v = clipParams.get(ty + "." + k);
        return v != null ? v : def;
    }

    private ArrayList<Node> parsePipeline(String key) {
        ArrayList<Node> out = new ArrayList<Node>();
        LinkedHashMap<String, Integer> seq = new LinkedHashMap<String, Integer>();
        for (String step : Films.s(key, "chain", "").split(",")) {
            step = step.trim();
            if (step.isEmpty()) continue;
            String[] pr = step.split(":", 2);
            String ty = pr[0], id = pr.length > 1 ? pr[1] : "";
            if (typeIdx(ty) < 0) continue;
            int n = seq.containsKey(ty) ? seq.get(ty) + 1 : 1; seq.put(ty, n);
            if (id.isEmpty()) id = String.valueOf(n);
            Node nd = new Node(); nd.type = ty; nd.id = id;
            if (ty.equals("overlay")) nd.list = Films.s(key, ty + "@" + id + ".list", "");
            if (ty.equals("lut")) {
                String pf = Films.props(key).getProperty("lut@" + id + ".file", "").trim();
                nd.file = pf.isEmpty() ? null : pf;
            }
            nd.p.put("enable", Films.f(key, ty + "@" + id + ".enable", 1f));
            nd.p.put("alpha", strengthOf(key, ty, id));
            for (String[] sp : PSPEC[pspecIdx(ty)]) {
                float v = Films.f(key, ty + "@" + id + "." + sp[0], Float.NaN);
                nd.p.put(sp[0], Float.isNaN(v) ? Films.f(key, ty + "." + sp[0], Float.parseFloat(sp[4])) : v);
            }
            out.add(nd);
        }
        return out;
    }

    private void addNode() {
        int ti = addSpin.getSelectedItemPosition();
        if (ti < 0) return;
        String ty = TYPES[ti]; int n = 1;
        for (Node nd : nodes) if (nd.type.equals(ty)) n++;
        Node nd = new Node(); nd.type = ty; nd.id = String.valueOf(n);
        nd.list = "";
        nd.p.put("enable", 1f);
        nd.p.put("alpha", 1f);
        for (String[] sp : PSPEC[pspecIdx(ty)]) nd.p.put(sp[0], Float.parseFloat(sp[4]));   // ti is the dropdown slot (overlay was removed): hue params live at PSPEC[7]
        nodes.add(nd); expanded = nodes.size() - 1;
        buildNodeUI(); renderPreview();
    }

    private String chainStr() {
        StringBuilder sb = new StringBuilder();
        for (Node nd : nodes) { if (sb.length() > 0) sb.append(','); sb.append(nd.type).append(':').append(nd.id); }
        return sb.toString();
    }

    private Map<String, Float> allParams() {
        LinkedHashMap<String, Float> m = new LinkedHashMap<String, Float>();
        for (Node nd : nodes) {
            m.put(nd.type + "@" + nd.id + ".enable", nd.p.get("enable"));
            m.put(nd.type + "@" + nd.id + ".alpha", nd.p.get("alpha"));
            for (String[] sp : PSPEC[pspecIdx(nd.type)]) m.put(nd.type + "@" + nd.id + "." + sp[0], nd.p.get(sp[0]));
        }
        return m;
    }

    private void savePipeline() {
        String f0 = selFilm();
        if (f0 == null) return;
        commitSlot();
        boolean wasSplit = Films.isSplit(f0);
        if (memLut != null) Films.setProp(f0, "lut", memLut);   // the only place lut= is written
        if (memSplit && !wasSplit) Films.enableSplit(f0);   // creates variant files (seeded from base)
        if (!memSplit && wasSplit) Films.setProp(f0, "daynight", "");
        if (memSplit) {
            // persist BOTH slots so the render engine always sees a complete pair
            saveSlot(f0 + ".day", nodesDay);
            saveSlot(f0 + ".night", nodesNight);
        } else {
            saveSlot(f0, nodes);
        }
        Toast.makeText(this, L.s("saved") + (memSplit ? L.s("savedSplit") : ""), Toast.LENGTH_SHORT).show();
    }

    /** Properties.load() reads ISO-8859-1; escape non-ASCII so a Chinese LUT filename survives
     *  the temporary EDITTMP configuration and resolves during preview. */
    private static String propEsc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c < 0x20 || c > 0x7e) b.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    /** write an in-memory slot (or flag-only base) into a pipelines key — preview staging, not user config */
    private void writeTmpPipeline(String key, ArrayList<Node> slot, String lutName, boolean splitFlag) throws Exception {
        StringBuilder sb = new StringBuilder();
        if (splitFlag) { sb.append("daynight=split\n").append("lut=").append(propEsc(lutName)).append('\n'); }
        else {
            ArrayList<Node> keep = nodes; nodes = slot;
            sb.append("lut=").append(propEsc(lutName)).append('\n').append("chain=").append(chainStr()).append('\n');
            for (Map.Entry<String, Float> e : allParams().entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            for (Node nd2 : slot) if (nd2.type.equals("overlay") && nd2.list.length() > 0)
                sb.append("overlay@").append(nd2.id).append(".list=").append(propEsc(nd2.list)).append('\n');
            nodes = keep;
        }
        FileOutputStream fo = new FileOutputStream(new File(Films.PIPE, key + ".properties"));
        fo.write(sb.toString().getBytes()); fo.close();
    }

    private void saveSlot(String key, ArrayList<Node> slot) {
        ArrayList<Node> keep = nodes;
        nodes = slot;   // reuse chainStr()/allParams()
        Films.savePipeline(key, chainStr(), allParams());
        for (Node nd2 : slot) if (nd2.type.equals("overlay"))
            Films.setProp(key, "overlay@" + nd2.id + ".list", nd2.list);
        for (Node nd2 : slot) if (nd2.type.equals("lut"))
            Films.setProp(key, "lut@" + nd2.id + ".file", nd2.file == null ? "" : nd2.file);
        nodes = keep;
    }

    // ---------- node UI ----------
    private void buildNodeUI() {
        nodesBox.removeAllViews();
        alphaBars.clear(); alphaOwners.clear(); alphaVals.clear();
        nodesBox.post(new Runnable() { public void run() {   // after rows are added below: card + re-theme
            for (int i = 0; i < nodesBox.getChildCount(); i++) {
                android.view.View c = nodesBox.getChildAt(i);
                if (c instanceof LinearLayout) {
                    Ux.card(c);
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
                    lp.setMargins(0, i == 0 ? 0 : Ux.dp(6), 0, Ux.dp(2));
                    c.setLayoutParams(lp);
                }
            }
            Ux.themeTree(nodesBox);
            for (int i = 0; i < alphaBars.size(); i++) {   // theming resets drawable levels — re-apply progress last
                float a = alphaOwners.get(i).p.get("alpha");   // capture BEFORE setProgress(0): the listener writes back
                alphaBars.get(i).setProgress(0);
                alphaBars.get(i).setProgress(Math.round(a * 1000f));
                alphaVals.get(i).setText(String.format(Locale.US, "%.2f", a));
            }
        }});
        String f0 = selFilm();
        boolean split = f0 != null && Films.isSplit(f0);
        if (dnRow != null) {   // checkbox always visible; tabs + preview only when split
            dnTabDay.setVisibility(split ? android.view.View.VISIBLE : android.view.View.GONE);
            dnTabNight.setVisibility(split ? android.view.View.VISIBLE : android.view.View.GONE);
            dnPrev.setVisibility(split ? android.view.View.VISIBLE : android.view.View.GONE);
        }
        updateDnUI();
        if (split && dnTabDay != null) {


        }
        for (int i = 0; i < nodes.size(); i++) {
            final int idx = i;
            final Node nd = nodes.get(i);
            LinearLayout row = new LinearLayout(this);
            final EyeView vis = new EyeView(this);
            boolean en = nd.p.get("enable") == null || nd.p.get("enable") > 0.5f;
            vis.setOpen(en);
            vis.setContentDescription(en ? L.s("hideNode") : L.s("showNode"));
            vis.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                boolean ne = (nd.p.get("enable") == null || nd.p.get("enable") > 0.5f);
                nd.p.put("enable", ne ? 0f : 1f);
                vis.setOpen(!ne);
                vis.setContentDescription(ne ? L.s("showNode") : L.s("hideNode"));
                renderPreview();
            }});
            row.addView(vis, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.32f));
            Button head = new Button(this);
            head.setText((expanded == idx ? "▼ " : "▶ ") + L.s(TLABEL[typeIdx(nd.type)]) + (nodes.size() > 0 ? (" " + nd.id) : ""));
            head.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { expanded = (expanded == idx) ? -1 : idx; buildNodeUI(); } });
            head.setGravity(android.view.Gravity.LEFT | android.view.Gravity.CENTER_VERTICAL);   // arrow + label left-aligned
            row.addView(head, new LinearLayout.LayoutParams(0, -2, 1.25f));

            boolean showAlpha = true;   // universal α on every node type (incl. bipolar sharp)
            TextView al = new TextView(this); al.setText("α"); al.setPadding(6, 18, 2, 0);
            if (showAlpha) row.addView(al, new LinearLayout.LayoutParams(-2, -2));
            Button amin = new Button(this); amin.setText("−"); amin.setMinWidth(0); amin.setMinimumWidth(0); amin.setPadding(0,0,0,0);
            SeekBar asb = new SeekBar(this);
            asb.setMax(1000); asb.setThumb(Ux.thumb98()); asb.setProgress(Math.round(nd.p.get("alpha") * 1000));
            alphaBars.add(asb); alphaOwners.add(nd);
            final TextView aval = new TextView(this);
            aval.setText(String.format(Locale.US, "%.2f", nd.p.get("alpha")));
            aval.setTypeface(Ux.seg(this));
            aval.setLetterSpacing(0.25f);
            aval.getPaint().setFakeBoldText(true);
            aval.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
            aval.setGravity(android.view.Gravity.CENTER);
            alphaVals.add(aval);
            final boolean[] astep = {false};
            asb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int v, boolean u) {
                    if (!astep[0]) nd.p.put("alpha", v / 1000f);
                    aval.setText(String.format(Locale.US, "%.2f", nd.p.get("alpha")));
                }
                public void onStartTrackingTouch(SeekBar s) {}
                public void onStopTrackingTouch(SeekBar s) { renderPreview(); }
            });
            Button apl = new Button(this); apl.setText("+"); apl.setMinWidth(0); apl.setMinimumWidth(0); apl.setPadding(0,0,0,0);
            LinearLayout acell = new LinearLayout(this); acell.setOrientation(LinearLayout.VERTICAL);
            acell.addView(asb, new LinearLayout.LayoutParams(-1, Ux.dp(22)));   // slider hugs the top edge
            LinearLayout abtnRow = new LinearLayout(this);                      // [−] value [+] on one line below
            abtnRow.addView(amin, new LinearLayout.LayoutParams(0, -2, 1f));
            abtnRow.addView(aval, new LinearLayout.LayoutParams(0, -2, 1.4f));
            abtnRow.addView(apl, new LinearLayout.LayoutParams(0, -2, 1f));
            acell.addView(abtnRow, new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT));
            row.addView(acell, new LinearLayout.LayoutParams(0, Ux.dp(46), showAlpha ? 1.0f : 0f));
            android.view.View.OnClickListener aclk = new android.view.View.OnClickListener() {
                public void onClick(android.view.View v) {
                    float dv = (v == apl) ? 0.1f : -0.1f;
                    float fv = Math.max(0f, Math.min(1f, Math.round((nd.p.get("alpha") + dv) * 10f) / 10f));
                    nd.p.put("alpha", fv);
                    astep[0] = true;
                    asb.setProgress(Math.round(fv * 1000));
                    astep[0] = false;
                    renderPreview();
                }
            };
            amin.setOnClickListener(aclk);
            apl.setOnClickListener(aclk);
            if (!showAlpha) { asb.setVisibility(android.view.View.GONE); }

            Button up = new Button(this); up.setText("↑"); up.setPadding(0, 0, 0, 0);
            up.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (idx > 0) { nodes.remove(idx); nodes.add(idx - 1, nd); expanded = idx - 1; buildNodeUI(); renderPreview(); } }});
            Button dn = new Button(this); dn.setText("↓"); dn.setPadding(0, 0, 0, 0);
            dn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (idx < nodes.size() - 1) { nodes.remove(idx); nodes.add(idx + 1, nd); expanded = idx + 1; buildNodeUI(); renderPreview(); } }});
            Button cp = new Button(this); cp.setText("⧉"); cp.setPadding(0, 0, 0, 0);
            cp.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                int c = 1;
                for (Node n2 : nodes) if (n2.type.equals(nd.type)) {
                    try { c = Math.max(c, Integer.parseInt(n2.id) + 1); } catch (Throwable ig) {} }
                Node nn = new Node(); nn.type = nd.type; nn.id = String.valueOf(c);
                nn.p.putAll(nd.p);
                int at = idx + 1;
                nodes.add(at, nn); expanded = at;
                buildNodeUI(); renderPreview(); }});
            Button del = new Button(this); del.setText("✕"); del.setPadding(0, 0, 0, 0);
            del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                nodes.remove(idx); expanded = -1; buildNodeUI(); renderPreview(); }});
            for (Button bt : new Button[]{up, dn, cp, del}) {
                bt.setMinWidth(0); bt.setMinimumWidth(0);
                row.addView(bt, new LinearLayout.LayoutParams(0, -2, 0.34f));
            }
            LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);   // header + expanded rows share ONE panel
            panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
            nodesBox.addView(panel);

            if (expanded == idx) {
                for (String[] sp : PSPEC[pspecIdx(nd.type)]) {
                    final String key = sp[0];
                    if (nd.type.equals("overlay") && key.equals("blend")) continue;   // rendered as spinner below
                    if (nd.type.equals("hue") && (key.equals("low") || key.equals("mid") || key.equals("high"))) continue;
                    if (nd.type.equals("hue") && key.equals("hue")) {   // rainbow bar picker
                        LinearLayout hr = new LinearLayout(this);
                        hr.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        TextView hl = new TextView(this); hl.setText(L.s("hueLabel")); hl.setPadding(16, 20, 4, 0);
                        hr.addView(hl, new LinearLayout.LayoutParams(-2, -2));
                        HueBar hb = new HueBar(this);
                        hb.setHue(nd.p.get("hue"));
                        final TextView hn = new TextView(this);
                        hn.setText(hb.name()); hn.setPadding(10, 20, 8, 0);
                        hb.cb = new HueCb() { public void pick(float h) {
                            nd.p.put("hue", h); hn.setText(hb.name());
                        } };
                        hr.addView(hb, new LinearLayout.LayoutParams(0, 46, 1.3f));
                        hr.addView(hn, new LinearLayout.LayoutParams(-2, -2));
                        panel.addView(hr, new LinearLayout.LayoutParams(-1, -2));
                        continue;
                    }
                    if (key.equals("low") || key.equals("mid") || key.equals("high")) continue;
                    final float mn = Float.parseFloat(sp[2]), mx = Float.parseFloat(sp[3]);
                    LinearLayout r = new LinearLayout(this);
                    r.setGravity(android.view.Gravity.CENTER_VERTICAL);   // slider centered like the alpha row
                    TextView lab = new TextView(this); lab.setText(L.s(sp[1])); lab.setPadding(16, 16, 8, 0);
                    r.addView(lab, new LinearLayout.LayoutParams(0, -2, 1f));
                    Button minus = new Button(this); minus.setText("−"); minus.setMinWidth(0); minus.setMinimumWidth(0); minus.setPadding(0,0,0,0);
                    r.addView(minus, new LinearLayout.LayoutParams(0, -2, 0.24f));
                    final SeekBar sb = new SeekBar(this);
                    sb.setMax(2000); sb.setThumb(Ux.thumb98());
                    sb.setProgress(Math.round((nd.p.get(key) - mn) / (mx - mn) * 2000));
                    final TextView val = new TextView(this);
                    final boolean fine = key.equals("threshold") || key.equals("thresh2");
                    final boolean med = nd.type.equals("hue") && (key.equals("shift") || key.equals("range"));   // 0.01 quantization
                    final String fmt = fine ? "%.4f" : "%.2f";
                    val.setText(String.format(Locale.US, fmt, nd.p.get(key)));
                    val.setTypeface(Ux.seg(this));
                    val.setLetterSpacing(0.25f);
                    val.getPaint().setFakeBoldText(true);
                    val.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
                    val.setPadding(8, 20, 12, 0);
                    final boolean[] stepping = {false};
                    sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                        public void onProgressChanged(SeekBar s, int v, boolean u) {
                            if (stepping[0]) return;          // programmatic setProgress: keep exact ±0.1 value
                            float fv = mn + (mx - mn) * v / 2000f;
                            if (med) fv = Math.round(fv * 100f) / 100f;
                            nd.p.put(key, fv); val.setText(String.format(Locale.US, fmt, fv));
                        }
                        public void onStartTrackingTouch(SeekBar s) {}
                        public void onStopTrackingTouch(SeekBar s) { renderPreview(); }
                    });
                    Button plus = new Button(this); plus.setText("+"); plus.setMinWidth(0); plus.setMinimumWidth(0); plus.setPadding(0,0,0,0);
                    r.addView(sb, new LinearLayout.LayoutParams(0, Ux.dp(22), 1.45f));   // same style as the alpha sliders
                    r.addView(plus, new LinearLayout.LayoutParams(0, -2, 0.24f));
                    r.addView(val, new LinearLayout.LayoutParams(0, -2, 0.5f));
                    final float mn2 = mn, mx2 = mx;
                    android.view.View.OnClickListener step = new android.view.View.OnClickListener() {
                        public void onClick(android.view.View v) {
                            float step1 = fine ? 0.001f : (med ? 0.01f : 0.1f);
                            float dv = (v == plus) ? step1 : -step1;
                            float grid = fine ? 1000f : (med ? 100f : 10f);
                            float fv = Math.max(mn2, Math.min(mx2, Math.round((nd.p.get(key) + dv) * grid) / grid));
                            nd.p.put(key, fv);
                            stepping[0] = true;
                            sb.setProgress(Math.round((fv - mn2) / (mx2 - mn2) * 2000));
                            stepping[0] = false;
                            val.setText(String.format(Locale.US, fmt, fv));
                            renderPreview();
                        }
                    };
                    minus.setOnClickListener(step);
                    plus.setOnClickListener(step);
                    panel.addView(r, new LinearLayout.LayoutParams(-1, -2));
                }
                if (nd.type.equals("lut")) {   // LUT file picker: custom (top) | luts/ + luts/imported
                    final String flm = editKey();
                    LinearLayout lr = new LinearLayout(this);
                    TextView ll = new TextView(this); ll.setText(L.s("lutFile")); ll.setPadding(16, 20, 4, 0);
                    lr.addView(ll, new LinearLayout.LayoutParams(-2, -2));
                    java.util.ArrayList<String> cl = listDirNames(CUSTOM_LUTS, ".cube");
                    int nCustom = cl.size();
                    if (nCustom > 0) cl.add(DIV);
                    try {
                        java.io.File[] a2 = new java.io.File(Films.LUTS).listFiles();
                        if (a2 != null) {
                            java.util.ArrayList<String> sys = new java.util.ArrayList<String>();
                            for (java.io.File f : a2) { String n = f.getName();
                                if (n.endsWith(".cube")) sys.add(n.substring(0, n.length() - 5)); }   // bare name, like the custom block
                            java.util.Collections.sort(sys);
                            cl.addAll(sys);
                        }
                        java.io.File[] a3 = new java.io.File(Films.LUTS + "/imported").listFiles();
                        if (a3 != null) for (java.io.File f : a3) { String n = f.getName();
                            if (n.endsWith(".cube")) { String p2 = n.substring(0, n.length() - 5); if (!cl.contains(p2)) cl.add(p2); } }
                    } catch (Throwable ig) {}
                    if (cl.isEmpty()) cl.add("lut.cube");
                    Spinner csp = new Spinner(this);
                    StdSpinnerAdapter cspA = new StdSpinnerAdapter(this, cl);
                    cspA.spin = csp;
                    if (nCustom > 0) cspA.div.add(nCustom);   // divider after the custom block
                    csp.setAdapter(cspA);
                    android.widget.FrameLayout cspW = Ux.wrapSpinner(this, csp);
                    String cur = nd.file != null ? nd.file
                               : (memLut != null ? memLut : Films.s(selFilm(), "lut", "lut.cube"));   // the file this node actually renders through
                    String curName = new java.io.File(cur).getName();
                    if (curName.endsWith(".cube")) curName = curName.substring(0, curName.length() - 5);
                    boolean matched = false;
                    for (int q = 0; q < cl.size(); q++) if (cl.get(q).equals(curName)) { csp.setSelection(q); matched = true; break; }
                    if (!matched) csp.setSelection(android.view.View.NO_ID);   // dangling reference: show empty
                    csp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                        public void onItemSelected(AdapterView<?> pp, View vv, int pos, long id2) {
                            String pick = cl.get(pos);
                            // per-node edit state: stored in the node, lands on disk at save. The bare
                            // filename is resolved by Films.lutFileByName() across luts/ + custom/luts/.
                            nd.file = pick + ".cube";
                            renderPreview();
                        }
                        public void onNothingSelected(AdapterView<?> pp) {}
                    });
                    lr.addView(cspW, new LinearLayout.LayoutParams(0, Ux.dp(38), 1.6f));
                    panel.addView(lr, new LinearLayout.LayoutParams(-1, -2));
                }
                if (nd.type.equals("grade") || nd.type.equals("hue")) {   // tonal-range qualifiers
                    LinearLayout zr = new LinearLayout(this);
                    TextView zl = new TextView(this); zl.setText(L.s("zone")); zl.setPadding(16, 20, 4, 0);
                    zr.addView(zl, new LinearLayout.LayoutParams(-2, -2));
                    String[] zn = {"high", "mid", "low"}; String[] zk = {"high", "mid", "low"};
                    for (int k = 0; k < 3; k++) {
                        final String kk = zk[k];
                        CheckBox cb = new CheckBox(this); cb.setText(zn[k]); cb.setChecked(nd.p.get(kk) > 0.5f);
                        cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) { nd.p.put(kk, v ? 1f : 0f); renderPreview(); }
                        });
                        zr.addView(cb, new LinearLayout.LayoutParams(0, -2, 1f));
                    }
                    nodesBox.addView(zr);
                }
            }
        }
    }

    // ---------- preview ----------
    private String selFilm() { return (String) filmSpin.getSelectedItem(); }
    /** editing target pipeline key: base, or .day/.night variant when split */
    private String editKey() {
        String f = selFilm();
        if (f == null) return f;
        if (Films.isSplit(f)) return f + (editNight ? ".night" : ".day");
        return f;
    }
    static final String CUSTOM_SCENES = "/sdcard/OpenFilm6K/custom/scenes";   // user reference photos
    static final String CUSTOM_LUTS = Films.CUSTOM_LUTS;                      // user .cube files (single source of truth)

    static java.util.ArrayList<String> listDirNames(String dir, String ext) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        java.io.File[] fs = new java.io.File(dir).listFiles();
        if (fs != null) for (java.io.File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;      // hidden temp artifacts (.stamped_src.jpg …) are not user content
            if (n.toLowerCase(java.util.Locale.US).endsWith(ext)) out.add(n.substring(0, n.length() - ext.length()));
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** dynamic scene list: custom reference photos on top + separator + system preview_*.jpg tags */
    private java.util.List<String> sceneList() {
        java.util.ArrayList<String> all = new java.util.ArrayList<String>();
        java.util.ArrayList<String> custom = listDirNames(CUSTOM_SCENES, ".jpg");
        all.addAll(custom);
        if (!custom.isEmpty()) all.add(DIV);
        java.io.File[] fs = new java.io.File("/sdcard/OpenFilm6K").listFiles();
        java.util.ArrayList<String> sys = new java.util.ArrayList<String>();
        if (fs != null) for (java.io.File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (n.startsWith("preview_") && n.endsWith(".jpg"))
                sys.add(n.substring(8, n.length() - 4));
        }
        java.util.Collections.sort(sys);
        all.addAll(sys);
        return all;
    }
    private void refreshSceneSpinner(String keep) {
        java.util.ArrayList<String> cs = listDirNames(CUSTOM_SCENES, ".jpg");
        java.util.ArrayList<String> tags = new java.util.ArrayList<String>(cs);   // custom tags (unchanged names)
        java.io.File[] fs = new java.io.File("/sdcard/OpenFilm6K").listFiles();
        java.util.ArrayList<String> sys = new java.util.ArrayList<String>();
        if (fs != null) for (java.io.File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (n.startsWith("preview_") && n.endsWith(".jpg"))
                sys.add(n.substring(8, n.length() - 4));
        }
        java.util.Collections.sort(sys);
        int divAt = -1;
        if (!cs.isEmpty()) { divAt = cs.size(); tags.add(DIV); }
        tags.addAll(sys);
        java.util.ArrayList<String> disp = new java.util.ArrayList<String>();
        for (String t : tags) disp.add(t.equals(DIV) ? DIV : L.scene(t));   // localized display names
        StdSpinnerAdapter a = new StdSpinnerAdapter(this, disp);
        a.spin = sceneSpin;
        if (divAt >= 0) a.div.add(divAt);
        sceneSpin.setAdapter(a);
        if (keep != null) for (int i = 0; i < disp.size(); i++) if (disp.get(i).equals(L.scene(keep)) || disp.get(i).equals(keep)) { sceneSpin.setSelection(i); break; }
    }
    private String sceneTag() {
        Object it = sceneSpin.getSelectedItem();
        return it == null ? "bar1" : L.tagOf(it.toString());   // reverse-map display name -> file tag
    }
    private String sceneFile() {
        String t = sceneTag();
        java.io.File cf = new java.io.File(CUSTOM_SCENES, t + ".jpg");
        if (cf.exists()) return cf.getAbsolutePath();   // custom reference photo wins on name clash
        return "/sdcard/OpenFilm6K/preview_" + t + ".jpg";
    }

    // ---- settings dialog: manage custom reference photos & LUTs (win98 chrome) ----
    /** settings row group: [import+] [combobox of custom assets] [delete X] inside an etched labeled frame */
    private android.widget.FrameLayout settingsGroup(String label, final String dir, final String ext,
                                                      final int reqCode, final android.app.Dialog dlg) {
        final EditorActivity self = this;
        android.widget.FrameLayout g = new android.widget.FrameLayout(this);
        android.widget.LinearLayout inner = new android.widget.LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(android.view.Gravity.CENTER_VERTICAL);
        inner.setBackground(new Ux.Etched());
        inner.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        // import button
        Button add = new Button(this); add.setText("+"); add.setMinWidth(0); add.setMinimumWidth(0); add.setPadding(0, 0, 0, 0);
        add.setContentDescription(L.s("btnImport"));
        add.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            it.setType("*/*");
            try { self.startActivityForResult(it, reqCode); } catch (Throwable e) { MainActivity.say("picker " + e); }
        }});
        inner.addView(add, new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34)));
        // combobox of custom assets
        final Spinner sp = new Spinner(this);
        final Runnable[] refill = new Runnable[1];
        refill[0] = new Runnable() { public void run() {
            java.util.ArrayList<String> names = listDirNames(dir, ext);
            if (names.isEmpty()) names.add(L.s("noneItem"));
            StdSpinnerAdapter a = new StdSpinnerAdapter(self, names);
            a.spin = sp;
            sp.setAdapter(a);
        }};
        refill[0].run();
        if (reqCode == 1001) setSceneSpin = sp; else setLutSpin = sp;   // remembered for post-import selection
        android.widget.FrameLayout spW = Ux.wrapSpinner(this, sp);
        inner.addView(spW, new LinearLayout.LayoutParams(0, Ux.dp(38), 1f));
        // delete button: removes the selected asset
        Button del = new Button(this); del.setText("✕"); del.setMinWidth(0); del.setMinimumWidth(0); del.setPadding(0, 0, 0, 0);
        del.setContentDescription(L.s("btnDelete"));
        del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Object it = sp.getSelectedItem();
            if (it == null || it.toString().equals(L.s("noneItem"))) { MainActivity.say(L.s("noDelTarget")); return; }
            new java.io.File(dir, it.toString() + ext).delete();
            MainActivity.say(L.s("deleted") + it + ext);
            refill[0].run();
            refreshSceneSpinner(sceneTag());   // dropdowns pick up the removal
            buildNodeUI();
            renderPreview();
        }});
        android.widget.LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34));
        dlp.leftMargin = Ux.dp(4);
        inner.addView(del, dlp);
        TextView lab = new TextView(this); lab.setText(label); Ux.styleHeader(lab);
        g.setClipChildren(false);   // label rides the frame edge half a glyph high — keep it unclipped
        // structural safety: the label lives INSIDE g's own bounds (no negative-margin reliance),
        // straddling inner's top border from above — no parent can ever clip it
        android.widget.FrameLayout.LayoutParams ilp = new android.widget.FrameLayout.LayoutParams(-1, -2);
        ilp.topMargin = Ux.dp(10);
        g.addView(inner, ilp);
        android.widget.FrameLayout.LayoutParams llp = new android.widget.FrameLayout.LayoutParams(-2, -2);
        llp.leftMargin = Ux.dp(10);
        llp.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        g.addView(lab, llp);
        return g;   // no wrapping layout: a clipping parent would cut the label riding the frame
    }

    /** delete-film confirm: win98 message box — warning icon + text + buttons (same chrome as settings) */
    private void showDelFilm(final String n) {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);
        box.setPadding(fp, fp, fp, fp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(12);
        body.setPadding(bp, bp, bp, bp);
        // icon + message row
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(R.drawable.warn32);
        row.addView(iv, new LinearLayout.LayoutParams(Ux.dp(32), Ux.dp(32)));
        TextView msg = new TextView(this);
        msg.setText(L.s("confirmDel") + n + L.s("delCfgTail"));
        msg.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY)); msg.setTextColor(Ux.TXT);
        msg.setPadding(Ux.dp(12), 0, 0, 0);
        row.addView(msg, new LinearLayout.LayoutParams(0, -2, 1f));
        body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        // buttons: centered, win98 width
        LinearLayout rowBtn = new LinearLayout(this);
        Button del = new Button(this); del.setText(L.s("btnDelete"));
        del.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            new java.io.File(Films.PIPE, n + ".properties").delete();
            Films.reload(n);
            dlg.dismiss();
            rebuildFilmSpinner(null);
        }});
        rowBtn.addView(del, new LinearLayout.LayoutParams(0, -2, 1f));
        Button cancel = new Button(this); cancel.setText(L.s("btnCancel"));
        cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        rowBtn.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(-1, -2);
        rbp.topMargin = Ux.dp(16);
        body.addView(rowBtn, rbp);
        Ux.themeTree(body);
        box.addView(body, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView ttl = new TextView(this); ttl.setText(L.s("delFilm")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        tb.addView(ttl, new LinearLayout.LayoutParams(0, -2, 1f));
        Button x = new Button(this); x.setText("✕"); x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            w.setLayout(Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24)), -2);
        }
        dlg.show();
    }

    /** new-film dialog: name + blank/copy-of-current choice, win98 chrome identical to the settings dialog */
    private void showNewFilm() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);
        box.setPadding(fp, fp, fp, fp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);
        // group: name
        android.widget.FrameLayout g1 = new android.widget.FrameLayout(this);
        LinearLayout g1i = new LinearLayout(this);
        g1i.setOrientation(LinearLayout.VERTICAL);
        g1i.setBackground(new Ux.Etched());
        g1i.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint(L.s("newFilmName"));
        et.setSingleLine(true);
        et.setBackground(Ux.sunkenField());
        et.setPadding(Ux.dp(8), Ux.dp(8), Ux.dp(8), Ux.dp(8));
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        g1i.addView(et, new LinearLayout.LayoutParams(-1, -2));
        final Button[] okRef = new Button[1];   // create button, toggled by name emptiness
        et.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence cs, int a, int b, int c2) {}
            public void onTextChanged(CharSequence cs, int a, int b, int c2) {}
            public void afterTextChanged(android.text.Editable e2) {
                if (okRef[0] != null) {
                    boolean has = e2.toString().trim().length() > 0;
                    okRef[0].setEnabled(has);
                    okRef[0].setAlpha(has ? 1f : 0.38f);
                }
            }
        });
        TextView g1l = new TextView(this); g1l.setText(L.s("filmName")); Ux.styleHeader(g1l);
        g1.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams g1il = new android.widget.FrameLayout.LayoutParams(-1, -2);
        g1il.topMargin = Ux.dp(10);
        g1.addView(g1i, g1il);
        android.widget.FrameLayout.LayoutParams g1ll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        g1ll.leftMargin = Ux.dp(10);
        g1ll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        g1.addView(g1l, g1ll);
        body.addView(g1, new LinearLayout.LayoutParams(-1, -2));
        // group: blank / copy radio pair
        android.widget.FrameLayout g2 = new android.widget.FrameLayout(this);
        LinearLayout g2i = new LinearLayout(this);
        g2i.setOrientation(LinearLayout.VERTICAL);
        g2i.setBackground(new Ux.Etched());
        g2i.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final boolean[] copyMode = {true};   // default: copy the current film
        android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        rg.setOrientation(LinearLayout.VERTICAL);
        android.widget.RadioButton rbBlank = new android.widget.RadioButton(this);
        rbBlank.setText(L.s("blankFilm"));
        rbBlank.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY)); rbBlank.setTextColor(Ux.TXT);
        rbBlank.setButtonDrawable(Ux.radio98(EditorActivity.this));
        rbBlank.setPadding(Ux.dp(8), Ux.dp(6), Ux.dp(8), Ux.dp(6));
        android.widget.RadioButton rbCopy = new android.widget.RadioButton(this);
        String curName = selFilm() != null ? selFilm() : "";
        rbCopy.setText(L.s("copyCurFilm") + (curName.isEmpty() ? "" : " (" + curName + ")"));
        rbCopy.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY)); rbCopy.setTextColor(Ux.TXT);
        rbCopy.setButtonDrawable(Ux.radio98(EditorActivity.this));
        rbCopy.setPadding(Ux.dp(8), Ux.dp(6), Ux.dp(8), Ux.dp(6));
        rg.addView(rbBlank); rg.addView(rbCopy);
        rg.check(rbCopy.getId());
        rg.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.RadioGroup g, int id) { copyMode[0] = (id == rbCopy.getId()); }
        });
        g2i.addView(rg, new LinearLayout.LayoutParams(-1, -2));
        TextView g2l = new TextView(this); g2l.setText(L.s("createMode")); Ux.styleHeader(g2l);
        g2.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams g2il = new android.widget.FrameLayout.LayoutParams(-1, -2);
        g2il.topMargin = Ux.dp(10);
        g2.addView(g2i, g2il);
        android.widget.FrameLayout.LayoutParams g2ll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        g2ll.leftMargin = Ux.dp(10);
        g2ll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        g2.addView(g2l, g2ll);
        android.widget.LinearLayout.LayoutParams g2p = new LinearLayout.LayoutParams(-1, -2);
        g2p.topMargin = Ux.dp(14);
        body.addView(g2, g2p);
        // ok / cancel row
        LinearLayout rowBtn = new LinearLayout(this);
        Button ok = new Button(this); ok.setText(L.s("create"));
        okRef[0] = ok;
        ok.setEnabled(false); ok.setAlpha(0.38f);   // empty name at open -> disabled
        ok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            final String n2 = et.getText().toString().trim().replaceAll("[/\\\\]", "_");   // any name allowed (incl. Chinese); only path separators are replaced
            if (n2.isEmpty()) { MainActivity.say(L.s("invalidName")); return; }
            if (new java.io.File(Films.PIPE, n2 + ".properties").exists()) { MainActivity.say(L.s("exists") + n2); return; }
            try {
                if (copyMode[0]) {   // copy current film (base + day/night variants), re-marked as user film
                    String cur = selFilm();
                    if (cur == null || cur.isEmpty()) { MainActivity.say(L.s("noFilmToDelete")); return; }
                    copyPropsFile(cur, n2, true);
                    copyPropsFile(cur + ".day", n2 + ".day", false);
                    copyPropsFile(cur + ".night", n2 + ".night", false);
                } else {
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(Films.PIPE, n2 + ".properties"));
                    fo.write(("origin=user\nlut=" + n2 + ".cube\nchain=lut:1\nlut@1.on=1.0\n").getBytes()); fo.close();
                }
                Films.reload(n2); Films.reload(n2 + ".day"); Films.reload(n2 + ".night");
            } catch (Throwable e) { MainActivity.say(L.s("createFail") + e); return; }
            dlg.dismiss();
            rebuildFilmSpinner(n2);
        }});
        rowBtn.addView(ok, new LinearLayout.LayoutParams(0, -2, 1f));
        Button cancel = new Button(this); cancel.setText(L.s("btnCancel"));
        cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        rowBtn.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(-1, -2);
        rbp.topMargin = Ux.dp(14);
        body.addView(rowBtn, rbp);
        Ux.themeTree(body);   // theme BEFORE mounting the title bar
        box.addView(body, new LinearLayout.LayoutParams(-1, -2));
        // win98 tool-dialog title bar (identical to settings)
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView ttl = new TextView(this); ttl.setText(L.s("newFilm")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        tb.addView(ttl, new LinearLayout.LayoutParams(0, -2, 1f));
        Button x = new Button(this); x.setText("✕"); x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            w.setLayout(Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24)), -2);
        }
        dlg.show();
        et.requestFocus();   // open straight into typing the name
    }

    /** copy a pipeline properties file to a new name; markUser forces origin=user on the new base */
    private void copyPropsFile(String from, String to, boolean markUser) {
        java.io.File src = new java.io.File(Films.PIPE, from + ".properties");
        if (!src.exists()) return;
        try {
            java.util.Properties pr = new java.util.Properties();
            java.io.FileInputStream fi = new java.io.FileInputStream(src);
            pr.load(fi); fi.close();
            if (markUser) pr.setProperty("origin", "user");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(Films.PIPE, to + ".properties"));
            pr.store(fo, null); fo.close();
        } catch (Throwable e) { MainActivity.say("copy " + from + " " + e); }
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean now = MainActivity.storageGranted(this);
        if (now != hadStorage) {           // permission toggled while we were away: reload data by rebuilding the page
            hadStorage = now;
            recreate();
            return;
        }
        MainActivity.firstRunFlow(this);   // re-check after returning from the permission screen
        MainActivity.permResume(this);     // continue the keep-alive chain (battery after accessibility)
        if (!MainActivity.installing) MainActivity.permFlow(this);   // never over the install chain
        if (settingsDlg != null && settingsDlg.isShowing()) {   // returning from a system settings screen: refresh statuses
            try { settingsDlg.dismiss(); } catch (Throwable ig) {}
            showSettings();
        }
        refreshSpyBtn();                   // storage may have been granted/revoked while away: re-render
    }

    /** sync the title-bar Rewind button checkbox */
    private void refreshRewindBtn() {
        if (rewindChkView == null) return;
        rewindChkView.setImageDrawable(Ux.checkbox98(this, getSharedPreferences("of6k", 0).getBoolean("rewind_on", false)));
    }

    /** sync the title-bar FTP button: plain checkbox (no storage requirement) */
    private void refreshFtpBtn() {
        if (ftpChkView == null) return;
        ftpChkView.setImageDrawable(Ux.checkbox98(this, getSharedPreferences("of6k", 0).getBoolean("ftp_on", false)));
    }

    /** sync the title-bar spy button: warning icon when storage is missing, otherwise the spy_on checkbox */
    void refreshSpyBtn() {
        if (spyChkView == null) return;
        if (!MainActivity.storageGranted(this)) spyChkView.setImageDrawable(Ux.warn98(this));
        else spyChkView.setImageDrawable(Ux.checkbox98(this, getSharedPreferences("of6k", 0).getBoolean("spy_on", false)));
    }

    /** one group of the settings / spy dialogs — the FIRST group sits flush with the top of the body
     *  and the rest get the SAME small gap, so the vertical rhythm is identical in both dialogs. */
    private void addGroup(LinearLayout body, View g) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        if (body.getChildCount() > 0) p.topMargin = Ux.dp(8);
        body.addView(g, p);
    }

    /** show a dialog owned by this activity and register it with the app-wide arbiter */
    private void showOwned(final android.app.Dialog dlg) {
        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            public void onDismiss(android.content.DialogInterface d) { if (MainActivity.activeDlg == dlg) MainActivity.activeDlg = null; }
        });
        MainActivity.activeDlg = dlg;
        dlg.show();
    }


    /** build the dialog content as a FrameLayout: the scroll view fills the window and the
     *  title bar is drawn ON TOP of it (FrameLayout stacking, no reorder), content padded below. */
    private android.widget.FrameLayout dialogRoot(android.widget.ScrollView sv, android.view.View tb) {
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        int fp = Ux.dp(2);   // inset: the raised bevel frame is the window background
        root.setPadding(fp, fp, fp, fp);
        root.addView(sv, new android.widget.FrameLayout.LayoutParams(-1, -1));
        root.addView(tb, new android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.TOP));
        tb.bringToFront();   // safe here: FrameLayout children do not reorder the layout
        return root;
    }

    private void fitScrolled(android.app.Dialog dlg, android.view.ViewGroup root, android.view.View tb,
                             android.view.View body, android.widget.ScrollView sv, int wp) {
        tb.measure(android.view.View.MeasureSpec.makeMeasureSpec(wp, android.view.View.MeasureSpec.EXACTLY),
                   android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
        int tbH = tb.getMeasuredHeight();
        if (tbH <= 0) tbH = Ux.dp(34);
        sv.setPadding(0, tbH, 0, 0);
        body.measure(android.view.View.MeasureSpec.makeMeasureSpec(wp, android.view.View.MeasureSpec.EXACTLY),
                     android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
        int h = Math.min(maxH, body.getMeasuredHeight() + tbH + Ux.dp(8));
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            w.setLayout(wp, h);
        }
    }

    /** settings group: on-device denoise — which intake paths, and the ISO / day-night trigger */
    private android.view.View denoiseGroup() {
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        final android.widget.FrameLayout g = new android.widget.FrameLayout(this);
        final LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(new Ux.Etched());
        c.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));

        final String[] keys = Denoise.MODES;
        String[] names = {L.s("dnCam"), L.s("dnSpy"), L.s("dnFtp"), L.s("dnRewind"), L.s("dnLuma")};
        String cur = pf.getString("dn_modes", "");
        final java.util.LinkedHashSet<String> sel = new java.util.LinkedHashSet<String>();
        if (cur != null && cur.length() > 0) for (String one : cur.split(",")) if (one.length() > 0) sel.add(one);
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            int cnt = 3;   // always 3 columns so Luma lines up under Spy
            for (int i = 0; i < cnt; i++) {
                final int idx = row * 3 + i;
                if (idx >= keys.length) {   // empty cell keeps the column grid
                    r.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, -2, 1f));
                    continue;
                }
                CheckBox bx = new CheckBox(this);
                bx.setText(names[idx]);
                bx.setButtonDrawable(Ux.checkbox98States(this));
                bx.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
                bx.setChecked(sel.contains(keys[idx]));
                bx.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                        if (v) sel.add(keys[idx]); else sel.remove(keys[idx]);
                        StringBuilder sb = new StringBuilder();
                        for (String one : keys) if (sel.contains(one)) { if (sb.length() > 0) sb.append(','); sb.append(one); }
                        pf.edit().putString("dn_modes", sb.toString()).commit();
                    }
                });
                r.addView(bx, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            if (row > 0) rlp.topMargin = Ux.dp(6);   // breathing room between the two checkbox rows
            c.addView(r, rlp);
        }

        final LinearLayout isoRow = new LinearLayout(this);
        isoRow.setOrientation(LinearLayout.HORIZONTAL);
        isoRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView isoLb = new TextView(this);
        isoLb.setText(L.s("dnIsoLabel"));
        isoLb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        isoLb.setTextColor(Ux.TXT);
        isoRow.addView(isoLb, new LinearLayout.LayoutParams(-2, -2));
        final android.widget.EditText isoEd = new android.widget.EditText(this);
        isoEd.setTag("dnIsoEd");
        isoEd.setText(String.valueOf(pf.getInt("dn_iso", 800)));
        isoEd.setSingleLine();
        isoEd.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        isoEd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        isoEd.setTextColor(Ux.TXT);
        isoEd.setBackground(Ux.sunkenField());
        isoEd.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(6));
        isoEd.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s1, int a, int b, int d) {}
            public void onTextChanged(CharSequence s1, int a, int b, int d) {}
            public void afterTextChanged(android.text.Editable e) {
                try {
                    int v = Integer.parseInt(e.toString().trim());
                    if (v > 0) pf.edit().putInt("dn_iso", v).commit();
                } catch (Throwable ignored) {}
            }
        });
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, Ux.dp(38), 1f);
        ip.leftMargin = Ux.dp(8);
        isoRow.addView(isoEd, ip);

        final LinearLayout tonRow = new LinearLayout(this);
        tonRow.setOrientation(LinearLayout.HORIZONTAL);
        tonRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        final TextView tonVal = new TextView(this);
        tonVal.setText(String.format(java.util.Locale.US, "%.2f", pf.getFloat("dn_tonal", 0.5f)));
        tonVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        tonVal.setTextColor(Ux.TXT);
        final android.widget.SeekBar tonSk = new android.widget.SeekBar(this);
        tonSk.setMax(1000);
        tonSk.setThumb(Ux.thumb98());
        tonSk.setProgress((int) (pf.getFloat("dn_tonal", 0.5f) * 1000));
        tonSk.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                float f = v / 1000f;
                tonVal.setText(String.format(java.util.Locale.US, "%.2f", f));
                pf.edit().putFloat("dn_tonal", f).commit();
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, Ux.dp(22), 1f);
        sp.leftMargin = Ux.dp(8);
        tonRow.addView(tonSk, sp);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(Ux.dp(46), -2);
        tonRow.addView(tonVal, vp);

        final LinearLayout condRow = new LinearLayout(this);
        condRow.setOrientation(LinearLayout.HORIZONTAL);
        condRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView condLb = new TextView(this);
        condLb.setText(L.s("dnCond"));
        condLb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        condLb.setTextColor(Ux.TXT);
        condRow.addView(condLb, new LinearLayout.LayoutParams(-2, -2));
        Spinner csp = new Spinner(this);
        StdSpinnerAdapter csA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(java.util.Arrays.asList(
                new String[]{L.s("dnCondIso"), L.s("dnCondTonal")})));
        csA.spin = csp;
        csp.setAdapter(csA);
        final boolean[] tonalMode = {"tonal".equals(pf.getString("dn_by", "iso"))};
        csp.setSelection(tonalMode[0] ? 1 : 0);
        csp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                tonalMode[0] = pos == 1;
                pf.edit().putString("dn_by", tonalMode[0] ? "tonal" : "iso").commit();
                isoRow.setVisibility(tonalMode[0] ? View.GONE : View.VISIBLE);
                tonRow.setVisibility(tonalMode[0] ? View.VISIBLE : View.GONE);
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout cspW = Ux.wrapSpinner(this, csp);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, Ux.dp(38), 1f);
        cp.leftMargin = Ux.dp(8);
        condRow.addView(cspW, cp);

        // same label column width for both rows -> the combobox and the ISO field line up exactly
        int lw = Math.max((int) condLb.getPaint().measureText(condLb.getText().toString()),
                          (int) isoLb.getPaint().measureText(isoLb.getText().toString())) + Ux.dp(8);
        condLb.setLayoutParams(new LinearLayout.LayoutParams(lw, -2));
        isoLb.setLayoutParams(new LinearLayout.LayoutParams(lw, -2));

        // sky 2-band strength (0..1, 0 = off): same slider row as WatermarkActivity.num()
        final LinearLayout bandRow = new LinearLayout(this);
        bandRow.setOrientation(LinearLayout.HORIZONTAL);
        bandRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView bandLb = new TextView(this);
        bandLb.setText(L.s("dnBand"));
        bandLb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        bandLb.setTextColor(Ux.TXT);
        bandLb.setPadding(0, Ux.dp(4), 0, Ux.dp(2));
        int blw = Math.max(lw, (int) bandLb.getPaint().measureText(bandLb.getText().toString()) + Ux.dp(8));
        bandRow.addView(bandLb, new LinearLayout.LayoutParams(blw, -2));
        Button bandMinus = new Button(this); bandMinus.setText("\u2212");
        bandMinus.setMinWidth(0); bandMinus.setMinimumWidth(0); bandMinus.setPadding(0, 0, 0, 0);
        bandRow.addView(bandMinus, new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34)));
        final android.widget.SeekBar bandSk = new android.widget.SeekBar(this);
        bandSk.setMax(100);
        bandSk.setThumb(Ux.thumb98());
        bandSk.setProgress((int) (pf.getFloat("dn_band", 0.65f) * 100f));
        LinearLayout.LayoutParams bsp = new LinearLayout.LayoutParams(0, Ux.dp(34), 1f);
        bsp.leftMargin = Ux.dp(6);
        bandRow.addView(bandSk, bsp);
        Button bandPlus = new Button(this); bandPlus.setText("+");
        bandPlus.setMinWidth(0); bandPlus.setMinimumWidth(0); bandPlus.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams bplp = new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        bplp.leftMargin = Ux.dp(6);
        bandRow.addView(bandPlus, bplp);
        final TextView bandVal = new TextView(this);
        bandVal.setText(String.format(java.util.Locale.US, "%.0f%%", pf.getFloat("dn_band", 0.65f) * 100f));
        bandVal.setTypeface(Ux.seg(this));
        bandVal.setLetterSpacing(0.25f);
        bandVal.getPaint().setFakeBoldText(true);
        bandVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        bandVal.setGravity(android.view.Gravity.RIGHT);
        bandVal.setSingleLine(true);
        bandVal.setMinWidth(Ux.dp(56));
        LinearLayout.LayoutParams bvlp = new LinearLayout.LayoutParams(-2, -2);
        bvlp.leftMargin = Ux.dp(6);
        bandRow.addView(bandVal, bvlp);
        bandSk.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                bandVal.setText(String.format(java.util.Locale.US, "%d%%", v));
                pf.edit().putFloat("dn_band", v / 100f).commit();
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });
        bandMinus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { bandSk.setProgress(Math.max(0, bandSk.getProgress() - 1)); }
        });
        bandPlus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { bandSk.setProgress(Math.min(bandSk.getMax(), bandSk.getProgress() + 1)); }
        });

        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = Ux.dp(4);
        c.addView(condRow, rp);
        c.addView(isoRow, rp);
        c.addView(tonRow, rp);
        c.addView(bandRow, rp);
        isoRow.setVisibility(tonalMode[0] ? View.GONE : View.VISIBLE);
        tonRow.setVisibility(tonalMode[0] ? View.VISIBLE : View.GONE);

        TextView h = new TextView(this);
        h.setText(L.s("denoise"));
        Ux.styleHeader(h);
        g.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams il = new android.widget.FrameLayout.LayoutParams(-1, -2);
        il.topMargin = Ux.dp(10);
        g.addView(c, il);
        android.widget.FrameLayout.LayoutParams hl = new android.widget.FrameLayout.LayoutParams(-2, -2);
        hl.leftMargin = Ux.dp(10);
        hl.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        g.addView(h, hl);
        return g;
    }

    /** settings group: global grain-node strength coefficient (0..100% in 10% steps, default 100%) */
    private android.view.View grainGroup() {
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        final android.widget.FrameLayout g = new android.widget.FrameLayout(this);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(android.view.Gravity.CENTER_VERTICAL);
        c.setBackground(new Ux.Etched());
        c.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Button minus = new Button(this); minus.setText("\u2212");
        minus.setMinWidth(0); minus.setMinimumWidth(0); minus.setPadding(0, 0, 0, 0);
        c.addView(minus, new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34)));
        final android.widget.SeekBar sk = new android.widget.SeekBar(this);
        sk.setMax(100);
        sk.setThumb(Ux.thumb98());
        sk.setProgress(Math.round(pf.getFloat("grain_scale", 1f) * 100f));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, Ux.dp(34), 1f);
        sp.leftMargin = Ux.dp(6);
        c.addView(sk, sp);
        Button plus = new Button(this); plus.setText("+");
        plus.setMinWidth(0); plus.setMinimumWidth(0); plus.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        plp.leftMargin = Ux.dp(6);
        c.addView(plus, plp);
        final TextView gv = new TextView(this);
        gv.setTypeface(Ux.seg(this));
        gv.setLetterSpacing(0.25f);
        gv.getPaint().setFakeBoldText(true);
        gv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        gv.setGravity(android.view.Gravity.RIGHT);
        gv.setSingleLine(true);
        gv.setMinWidth(Ux.dp(56));
        final int[] cur = { Math.round(pf.getFloat("grain_scale", 1f) * 10f) };   // 0..10 (10% steps)
        gv.setText((cur[0] * 10) + "%");
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-2, -2);
        vlp.leftMargin = Ux.dp(6);
        c.addView(gv, vlp);
        sk.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                int step = Math.round(v / 10f);              // snap to 10% steps
                if (sb.getProgress() != step * 10) { sb.setProgress(step * 10); return; }
                if (step == cur[0]) return;
                cur[0] = step;
                gv.setText((step * 10) + "%");
                pf.edit().putFloat("grain_scale", step / 10f).commit();
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            public void onStopTrackingTouch(android.widget.SeekBar sb) { renderPreview(); }
        });
        minus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { sk.setProgress(Math.max(0, sk.getProgress() - 10)); }
        });
        plus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { sk.setProgress(Math.min(sk.getMax(), sk.getProgress() + 10)); }
        });
        TextView h = new TextView(this);
        h.setText(L.s("grainStrength"));
        Ux.styleHeader(h);
        g.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams il = new android.widget.FrameLayout.LayoutParams(-1, -2);
        il.topMargin = Ux.dp(10);
        g.addView(c, il);
        android.widget.FrameLayout.LayoutParams hl = new android.widget.FrameLayout.LayoutParams(-2, -2);
        hl.leftMargin = Ux.dp(10);
        hl.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        g.addView(h, hl);
        return g;
    }

    private void showSettings() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        settingsDlg = dlg;
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);   // group titles rise above their frames
        int fp = Ux.dp(2);   // inside the raised bevel frame drawn by the window background
        box.setPadding(fp, fp, fp, fp);
        box.setPadding(fp, fp, fp, fp);   // no top inset: the title bar sits flush under the bevel frame
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);
        // language switcher group: combobox only
        android.widget.FrameLayout lg = new android.widget.FrameLayout(this);
        android.widget.LinearLayout lgi = new android.widget.LinearLayout(this);
        lgi.setOrientation(LinearLayout.HORIZONTAL);
        lgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        lgi.setBackground(new Ux.Etched());
        lgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Spinner lsp = new Spinner(this);
        StdSpinnerAdapter lsA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(java.util.Arrays.asList(L.NAMES)));
        lsA.spin = lsp;
        lsp.setAdapter(lsA);
        for (int i = 0; i < L.CODES.length; i++) if (L.CODES[i].equals(L.lang)) { lsp.setSelection(i); break; }
        lsp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (!L.CODES[pos].equals(L.lang)) {
                    L.setLang(EditorActivity.this, L.CODES[pos]);
                    MainActivity.say(L.s("langChangedToast"));
                    dlg.dismiss();
                    recreate();   // rebuild the whole UI in the new language
                }
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout lspW = Ux.wrapSpinner(this, lsp);
        lgi.addView(lspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView lgl = new TextView(this); lgl.setText(L.s("langLabel")); Ux.styleHeader(lgl);
        lg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams il2 = new android.widget.FrameLayout.LayoutParams(-1, -2);
        il2.topMargin = Ux.dp(10);
        lg.addView(lgi, il2);
        android.widget.FrameLayout.LayoutParams ll3 = new android.widget.FrameLayout.LayoutParams(-2, -2);
        ll3.leftMargin = Ux.dp(10);
        ll3.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        lg.addView(lgl, ll3);
        addGroup(body, lg);
        // data & permissions group: incremental reinstall + one-tap keep-alive permissions
        android.widget.FrameLayout rg = new android.widget.FrameLayout(this);
        android.widget.LinearLayout rgi = new android.widget.LinearLayout(this);
        rgi.setOrientation(LinearLayout.HORIZONTAL);
        rgi.setGravity(android.view.Gravity.LEFT | android.view.Gravity.CENTER_VERTICAL);
        rgi.setBackground(new Ux.Etched());
        rgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Button rbtn = new Button(this);
        Ux.styleButton(rbtn); rbtn.setText(L.s("reinstallData"));
        rbtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (settingsDlg != null) settingsDlg.dismiss();
            MainActivity.showInstall(EditorActivity.this);
        }});
        rgi.addView(rbtn, new LinearLayout.LayoutParams(-2, Ux.dp(38)));
        Button batt = new Button(this);
        Ux.styleButton(batt); batt.setText(L.s("battOpt"));
        if (!MainActivity.battIgnored(this)) {   // only the required permission carries a warning
            batt.setCompoundDrawablesWithIntrinsicBounds(Ux.warn98(this), null, null, null);
            batt.setCompoundDrawablePadding(Ux.dp(4));
            batt.setEnabled(true);
            batt.setAlpha(1.0f);
        } else {                                 // granted: grey it out
            batt.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
            batt.setEnabled(false);
            batt.setAlpha(0.45f);
        }
        batt.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { MainActivity.requestBatt(EditorActivity.this); }});
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, Ux.dp(38));
        blp.leftMargin = Ux.dp(8);
        rgi.addView(batt, blp);
        Button a11y = new Button(this);
        Ux.styleButton(a11y); a11y.setText(L.s("keepA11y"));
        a11y.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);   // accessibility is optional: never a warning
        if (MainActivity.a11yEnabled(this)) { a11y.setEnabled(false); a11y.setAlpha(0.45f); }
        else { a11y.setEnabled(true); a11y.setAlpha(1.0f); }
        a11y.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { MainActivity.requestA11y(EditorActivity.this); }});
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, Ux.dp(38));
        alp.leftMargin = Ux.dp(8);
        rgi.addView(a11y, alp);
        android.widget.FrameLayout.LayoutParams rl2 = new android.widget.FrameLayout.LayoutParams(-1, -2);
        rl2.topMargin = Ux.dp(10);
        rg.addView(rgi, rl2);
        TextView rgl = new TextView(this);
        rgl.setText(L.s("dataPerms"));
        Ux.styleHeader(rgl);
        android.widget.FrameLayout.LayoutParams rll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        rll.leftMargin = Ux.dp(10);
        rll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        rg.addView(rgl, rll);
        rg.setClipChildren(false);
        addGroup(body, rg);
        // auto-save originals: copy every received upload into DCIM/OpenFilm6K_Original
        android.widget.FrameLayout og = new android.widget.FrameLayout(this);
        android.widget.LinearLayout ogi = new android.widget.LinearLayout(this);
        ogi.setOrientation(LinearLayout.VERTICAL);
        ogi.setBackground(new Ux.Etched());
        ogi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        CheckBox ogc = new CheckBox(this);
        ogc.setText(L.s("keepOrig"));
        ogc.setButtonDrawable(Ux.checkbox98States(this));
        ogc.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        ogc.setChecked(getSharedPreferences("of6k", 0).getBoolean("keep_orig", false));
        ogc.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                getSharedPreferences("of6k", 0).edit().putBoolean("keep_orig", v).commit();
            }
        });
        ogi.addView(ogc, new LinearLayout.LayoutParams(-2, -2));
        TextView ogl = new TextView(this);
        ogl.setText(L.s("groupOrig"));
        Ux.styleHeader(ogl);
        og.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams oil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        oil.topMargin = Ux.dp(10);
        og.addView(ogi, oil);
        android.widget.FrameLayout.LayoutParams oll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        oll.leftMargin = Ux.dp(10);
        oll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        og.addView(ogl, oll);
        addGroup(body, og);
        // preview watermark group (editor-only; the camera's own stamp choice is unaffected)
        android.widget.FrameLayout pg = new android.widget.FrameLayout(this);
        android.widget.LinearLayout pgi = new android.widget.LinearLayout(this);
        pgi.setOrientation(LinearLayout.HORIZONTAL);
        pgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        pgi.setBackground(new Ux.Etched());
        pgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final int[] stCodes = {0, 1, 2, 3, 6, 7};
        String[] stNames = {L.s("stNone"), L.s("stD"), L.s("stE"), L.s("stDE"), L.s("stF"), L.s("stFE")};
        Spinner psp = new Spinner(this);
        StdSpinnerAdapter psA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(java.util.Arrays.asList(stNames)));
        psA.spin = psp;
        psp.setAdapter(psA);
        int pvNow = Server.pvStamp(this);
        for (int i = 0; i < stCodes.length; i++) if (stCodes[i] == pvNow) { psp.setSelection(i); break; }
        psp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (stCodes[pos] != Server.pvStamp(EditorActivity.this)) {
                    getSharedPreferences("of6k", 0).edit().putInt("pvstamp", stCodes[pos]).commit();
                    renderPreview();
                }
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout pspW = Ux.wrapSpinner(this, psp);
        pgi.addView(pspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView pgl = new TextView(this); pgl.setText(L.s("pvStampLabel")); Ux.styleHeader(pgl);
        pg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams pil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        pil.topMargin = Ux.dp(10);
        pg.addView(pgi, pil);
        android.widget.FrameLayout.LayoutParams pll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        pll.leftMargin = Ux.dp(10);
        pll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        pg.addView(pgl, pll);
        addGroup(body, pg);
        // post-process group (漏光/划痕/蒙尘): multi-select; each category is randomised in the preview
        android.widget.FrameLayout qg = new android.widget.FrameLayout(this);
        android.widget.LinearLayout qgi = postSelector(pvPostSel(), new PostSel() {
            public void changed(java.util.LinkedHashSet<String> s3) {
                java.util.ArrayList<String> l2 = new java.util.ArrayList<String>(s3);
                java.util.Collections.sort(l2);
                StringBuilder sb2 = new StringBuilder();
                for (String c : l2) { if (sb2.length() > 0) sb2.append(','); sb2.append(c); }
                getSharedPreferences("of6k", 0).edit().putString("pvpost", sb2.toString()).commit();
                renderPreview();
            }
        });
        TextView qgl = new TextView(this); qgl.setText(L.s("ppPvLabel")); Ux.styleHeader(qgl);   // 预览后期处理
        qg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams qil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        qil.topMargin = Ux.dp(10);
        qg.addView(qgi, qil);
        android.widget.FrameLayout.LayoutParams qll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        qll.leftMargin = Ux.dp(10);
        qll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        qg.addView(qgl, qll);
        addGroup(body, qg);
        addGroup(body, settingsGroup(L.s("customScene"), CUSTOM_SCENES, ".jpg", 1001, dlg));
        addGroup(body, settingsGroup(L.s("customLut"), CUSTOM_LUTS, ".cube", 1002, dlg));
        addGroup(body, denoiseGroup());
        addGroup(body, grainGroup());
        Ux.themeTree(body);   // theme BEFORE mounting the title bar: themeTree would recolor the white title text
        android.view.View isoEdV = body.findViewWithTag("dnIsoEd");
        if (isoEdV instanceof android.widget.EditText) {   // themeTree repaints EditTexts: restore the sunken white field
            android.widget.EditText ed = (android.widget.EditText) isoEdV;
            ed.setBackground(Ux.sunkenField());
            ed.setTextColor(Ux.TXT);
            ed.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(6));
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ux.FACE);
        sv.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2));
        // win98 tool-dialog title bar: narrow, recessed navy bar, close button flush with bar height
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView tico = new TextView(this); tico.setText("⚙️"); tico.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(18)); tico.setTextColor(0xFF000000);   // same glyph as its title-bar button
        tico.setGravity(android.view.Gravity.CENTER);
        tb.addView(tico, new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView ttl = new TextView(this); ttl.setText(L.s("settings")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        android.widget.LinearLayout.LayoutParams ttlp = new android.widget.LinearLayout.LayoutParams(0, -2, 1f);
        ttlp.leftMargin = Ux.dp(6);
        tb.addView(ttl, ttlp);
        Button x = new Button(this); x.setText("✕"); x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));   // center on the inset bevel body
        Ux.styleButton(x);   // raised bevel chrome (title bar is mounted after themeTree)
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        android.widget.FrameLayout droot = dialogRoot(sv, tb);
        dlg.setContentView(droot);
        int wp0 = Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24));
        fitScrolled(dlg, droot, tb, body, sv, wp0);
        showOwned(dlg);
    }

    // ---- spy mode dialog (监视模式): master switch + film/stamp pickers + watched dirs ----
    /** luma mode dialog: camera Wi-Fi link + film/stamp/post groups (same sources as spy) + live transfer log.
     *  Manual trigger by design: the phone must join the camera SoftAP for the pull, which disconnects
     *  the current network until the transfer finishes and the previous link is restored. */
    private void showLuma() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);
        box.setPadding(fp, fp, fp, fp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);
        // group 1: Wi-Fi link — camera SoftAP ssid + password + transfer button on the right
        android.widget.FrameLayout wg = new android.widget.FrameLayout(this);
        LinearLayout wgi = new LinearLayout(this);
        wgi.setOrientation(LinearLayout.HORIZONTAL);
        wgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        wgi.setBackground(new Ux.Etched());
        wgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final android.widget.EditText ssidEd = new android.widget.EditText(this);
        ssidEd.setText(pf.getString("luma_ssid", ""));
        ssidEd.setHint("SSID");
        ssidEd.setSingleLine();
        ssidEd.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ssidEd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        ssidEd.setTextColor(Ux.TXT);
        ssidEd.setBackground(Ux.sunkenField());
        ssidEd.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(6));
        wgi.addView(ssidEd, new LinearLayout.LayoutParams(0, Ux.dp(38), 1.4f));
        final android.widget.EditText passEd = new android.widget.EditText(this);
        passEd.setText(pf.getString("luma_pass", ""));
        passEd.setHint(L.s("lumaPass"));
        passEd.setSingleLine();
        passEd.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passEd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        passEd.setTextColor(Ux.TXT);
        passEd.setBackground(Ux.sunkenField());
        passEd.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(6));
        android.widget.LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(0, Ux.dp(38), 1f);
        plp2.leftMargin = Ux.dp(6);
        wgi.addView(passEd, plp2);
        final Button[] goRef = new Button[1];
        Button go = new Button(this); Ux.styleButton(go); go.setText(L.s("lumaTransfer"));
        go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String ssid = ssidEd.getText().toString().trim();
            String pass = passEd.getText().toString();
            if (ssid.isEmpty() || pass.length() < 8) { lumaSay("ERR: ssid/password"); return; }
            pf.edit().putString("luma_ssid", ssid).putString("luma_pass", pass).commit();
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                lumaSay("need location permission");
                requestPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION"}, 7);
                return;
            }
            if (lumaBusy) return;
            lumaBusy = true; lumaCancel = false;
            if (goRef[0] != null) { goRef[0].setEnabled(false); goRef[0].setAlpha(0.38f); }
            String film = pf.getString("luma_film", selFilm());
            int mode = pf.getInt("luma_stamp", 0);
            String post = pf.getString("luma_post", "");
            final String fssid = ssid, fpass = pass;
            final String lumaWm = pf.getString("luma_wm", "");
            new Thread(new Runnable() { public void run() { runLuma(fssid, fpass, film, mode, post, lumaWm, goRef[0]); }}).start();
        }});
        goRef[0] = go;
        android.widget.LinearLayout.LayoutParams glp2 = new LinearLayout.LayoutParams(-2, Ux.dp(34));
        glp2.leftMargin = Ux.dp(6);
        wgi.addView(go, glp2);
        TextView wgl = new TextView(this); wgl.setText(L.s("lumaWifi")); Ux.styleHeader(wgl);
        wg.setClipChildren(false);
        Button lmRe = reimportButton(L.s("rewindReimport"), new Runnable() { public void run() {
            confirmAction(L.s("rewindReimport"), L.s("reimportConfirm"), new Runnable() { public void run() {
                LumaClient.resetImported(getApplicationContext());
                MainActivity.say(L.s("reimportCleared"));
                if (go != null) go.performClick();
            }});
        }});
        android.widget.FrameLayout.LayoutParams wgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        wgil.topMargin = Ux.dp(10);
        LinearLayout.LayoutParams lmrelp = new LinearLayout.LayoutParams(-2, Ux.dp(34));
        lmrelp.leftMargin = Ux.dp(6);
        wgi.addView(lmRe, Math.max(0, wgi.getChildCount() - 1), lmrelp);   // left of "transfer"
        wg.addView(wgi, wgil);
        android.widget.FrameLayout.LayoutParams wgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        wgll.leftMargin = Ux.dp(10);
        wgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        wg.addView(wgl, wgll);
        addGroup(body, wg);
        // group 2: film — same combobox source as the spy dialog, independent selection
        android.widget.FrameLayout fg = new android.widget.FrameLayout(this);
        LinearLayout fgi = new LinearLayout(this);
        fgi.setOrientation(LinearLayout.HORIZONTAL);
        fgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        fgi.setBackground(new Ux.Etched());
        fgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Spinner fsp = new Spinner(this);
        final java.util.List<String> films = filmChoices();
        StdSpinnerAdapter fsA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(films));
        fsA.spin = fsp;
        fsp.setAdapter(fsA);
        String curFilm = pf.getString("luma_film", selFilm());
        if (curFilm != null) for (int i = 0; i < films.size(); i++) if (films.get(i).equals(curFilm)) { fsp.setSelection(i); break; }
        fsp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= films.size()) return;
                String name = films.get(pos);
                if (DIV.equals(name)) return;
                if (!name.equals(pf.getString("luma_film", null)))
                    pf.edit().putString("luma_film", name).commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout fspW = Ux.wrapSpinner(this, fsp);
        fgi.addView(fspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView fgl = new TextView(this); fgl.setText(L.s("spyFilm")); Ux.styleHeader(fgl);
        fg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams fgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        fgil.topMargin = Ux.dp(10);
        fg.addView(fgi, fgil);
        android.widget.FrameLayout.LayoutParams fgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        fgll.leftMargin = Ux.dp(10);
        fgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        fg.addView(fgl, fgll);
        addGroup(body, fg);
        // group 3: stamp/border — the full C2 set, same codes as spy
        android.widget.FrameLayout sg = new android.widget.FrameLayout(this);
        LinearLayout sgi = new LinearLayout(this);
        sgi.setOrientation(LinearLayout.HORIZONTAL);
        sgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        sgi.setBackground(new Ux.Etched());
        sgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final java.util.List<Stamps.Entry> lumaStamps = Stamps.list();   // custom cards first
        java.util.List<String> lumaNames = new java.util.ArrayList<String>();
        for (Stamps.Entry e : lumaStamps) lumaNames.add(e.label);
        Spinner ssp = new Spinner(this);
        StdSpinnerAdapter ssA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(lumaNames));
        applyDiv(ssA, lumaNames);
        ssA.spin = ssp;
        ssp.setAdapter(ssA);
        ssp.setSelection(Stamps.indexFor(lumaStamps, pf.getInt("luma_stamp", 0), pf.getString("luma_wm", "")));
        ssp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= lumaStamps.size()) return;
                Stamps.Entry e = lumaStamps.get(pos);
                if (Stamps.isDiv(e)) return;
                if (e.wmId != null) pf.edit().putInt("luma_stamp", 15).putString("luma_wm", e.wmId).commit();
                else pf.edit().putInt("luma_stamp", Integer.parseInt(e.code)).putString("luma_wm", "").commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout sspW = Ux.wrapSpinner(this, ssp);
        sgi.addView(sspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView sgl = new TextView(this); sgl.setText(L.s("spyStamp")); Ux.styleHeader(sgl);
        sg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams sgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        sgil.topMargin = Ux.dp(10);
        sg.addView(sgi, sgil);
        android.widget.FrameLayout.LayoutParams sgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        sgll.leftMargin = Ux.dp(10);
        sgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        sg.addView(sgl, sgll);
        addGroup(body, sg);
        // group 4: post-process — same selector as spy
        android.widget.FrameLayout qg = new android.widget.FrameLayout(this);
        java.util.HashSet<String> lumaSel0 = new java.util.HashSet<String>();
        for (String c : pf.getString("luma_post", "").split(",")) if (c.trim().length() > 0) lumaSel0.add(c.trim());
        LinearLayout qgi = postSelector(lumaSel0, new PostSel() {
            public void changed(java.util.LinkedHashSet<String> s3) {
                java.util.ArrayList<String> l2 = new java.util.ArrayList<String>(s3);
                java.util.Collections.sort(l2);
                StringBuilder sb2 = new StringBuilder();
                for (String c : l2) { if (sb2.length() > 0) sb2.append(','); sb2.append(c); }
                pf.edit().putString("luma_post", sb2.toString()).commit();
            }
        });
        TextView qgl = new TextView(this); qgl.setText(L.s("ppLabel")); Ux.styleHeader(qgl);
        qg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams qil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        qil.topMargin = Ux.dp(10);
        qg.addView(qgi, qil);
        android.widget.FrameLayout.LayoutParams qll2 = new android.widget.FrameLayout.LayoutParams(-2, -2);
        qll2.leftMargin = Ux.dp(10);
        qll2.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        qg.addView(qgl, qll2);
        addGroup(body, qg);
        // group 5: transfer log — white sunken pane, appended live from the worker
        android.widget.FrameLayout lg = new android.widget.FrameLayout(this);
        LinearLayout lgi = new LinearLayout(this);
        lgi.setOrientation(LinearLayout.VERTICAL);
        lgi.setBackground(new Ux.Etched());
        lgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        lumaProgView = new TextView(this);
        lumaProgView.setText(L.s("lumaIdle"));
        lumaProgView.setTextColor(Ux.TXT);
        lumaProgView.setTypeface(android.graphics.Typeface.MONOSPACE);
        lumaProgView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
        lumaProgView.setSingleLine(true);
        lumaProgView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lgi.addView(lumaProgView, new LinearLayout.LayoutParams(-1, -2));
        lumaBar = new Ux.Progress98(this);
        lumaBar.setMax(1);
        lumaBar.setProgress(0);
        android.widget.LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, Ux.dp(18));
        blp.topMargin = Ux.dp(8);
        lgi.addView(lumaBar, blp);
        lumaCntView = new TextView(this);
        lumaCntView.setTextColor(Ux.TXT);
        lumaCntView.setTypeface(android.graphics.Typeface.MONOSPACE);
        lumaCntView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 2));
        lumaCntView.setSingleLine(true);
        lumaCntView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lumaCntView.setText("0 / 0");
        android.widget.LinearLayout.LayoutParams clp3 = new LinearLayout.LayoutParams(-1, -2);
        clp3.topMargin = Ux.dp(4);
        lgi.addView(lumaCntView, clp3);
        TextView lgl = new TextView(this); lgl.setText(L.s("lumaProgress")); Ux.styleHeader(lgl);
        lg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams lgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        lgil.topMargin = Ux.dp(10);
        lg.addView(lgi, lgil);
        android.widget.FrameLayout.LayoutParams lgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        lgll.leftMargin = Ux.dp(10);
        lgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        lg.addView(lgl, lgll);
        addGroup(body, lg);
        Ux.themeTree(body);
        // themeTree repaints EditTexts with the face color: put the sunken white look back
        for (android.widget.EditText ed : new android.widget.EditText[]{ssidEd, passEd}) {
            ed.setBackground(Ux.sunkenField());
            ed.setTextColor(Ux.TXT);
            ed.setPadding(Ux.dp(6), Ux.dp(6), Ux.dp(6), Ux.dp(6));
        }
        box.addView(body, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView tico = new TextView(this); tico.setText("L"); tico.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tico.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(18)); tico.setTextColor(0xFF000000);
        tico.setGravity(android.view.Gravity.CENTER);
        tb.addView(tico, new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView ttl = new TextView(this); ttl.setText(L.s("lumaMode")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        android.widget.LinearLayout.LayoutParams ttlp = new android.widget.LinearLayout.LayoutParams(0, -2, 1f);
        ttlp.leftMargin = Ux.dp(6);
        tb.addView(ttl, ttlp);
        Button x = new Button(this); x.setText("✕");
        Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        android.widget.ScrollView lsv = new android.widget.ScrollView(this);
        lsv.setBackgroundColor(Ux.FACE);
        if (body.getParent() != null) ((android.view.ViewGroup) body.getParent()).removeView(body);   // body already sits in box
        lsv.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2));
        android.widget.FrameLayout lroot = dialogRoot(lsv, tb);
        dlg.setContentView(lroot);
        int lwp = Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24));
        fitScrolled(dlg, lroot, tb, body, lsv, lwp);
        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() { public void onDismiss(android.content.DialogInterface d) {
            lumaCancel = true;   // signal the worker; it still restores the network before exiting
            lumaProgView = null;
            lumaBar = null;
            lumaCntView = null;
        }});
        showOwned(dlg);
    }

    private void lumaSay(String s) {
        Engine.dbg("luma ui: " + s);   // mirror every progress line into debug.txt
        if (lumaProgView != null) {
            final String m = s;
            runOnUiThread(new Runnable() { public void run() { if (lumaProgView != null) lumaProgView.setText(m); }});
        }
    }

    private void lumaProg(final int v) {   // v: 0=clear, 1000=fill to max
        runOnUiThread(new Runnable() { public void run() {
            if (lumaBar == null) return;
            lumaBar.setProgress(v >= 1000 ? lumaBarMax : 0);
        }});
    }

    /** import a LUT stream: plain .cube saved as-is; .zip auto-extracted, every .cube entry imported.
     *  Returns the first imported cube file name (null on failure / nothing found). */
    private String importLutStream(android.net.Uri uri, String displayName) {
        java.util.List<String> done = new java.util.ArrayList<String>();
        String low = displayName == null ? "" : displayName.toLowerCase(java.util.Locale.US);
        try {
            java.io.File dirL = new java.io.File(CUSTOM_LUTS);
            dirL.mkdirs();
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (low.endsWith(".zip")) {
                java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(in);
                java.util.zip.ZipEntry e;
                byte[] buf = new byte[65536];
                while ((e = z.getNextEntry()) != null) {
                    String en = e.getName();
                    int slash = en.lastIndexOf('/');
                    String base = slash >= 0 ? en.substring(slash + 1) : en;
                    if (base.toLowerCase(java.util.Locale.US).endsWith(".cube") && !e.isDirectory()) {
                        base = base.replaceAll("[/\\:]", "_");
                        java.io.File dst = new java.io.File(dirL, base);
                        java.io.FileOutputStream fo = new java.io.FileOutputStream(dst);
                        int n;
                        while ((n = z.read(buf)) > 0) fo.write(buf, 0, n);
                        fo.close();
                        done.add(base);
                    }
                }
                z.close();
            } else {
                String base = (displayName == null || displayName.trim().isEmpty()) ? "imported.cube" : displayName.replaceAll("[/\\:]", "_");
                if (!base.toLowerCase(java.util.Locale.US).endsWith(".cube")) base = base + ".cube";
                java.io.File dst = new java.io.File(dirL, base);
                java.io.FileOutputStream fo = new java.io.FileOutputStream(dst);
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                fo.close(); in.close();
                done.add(base);
            }
        } catch (Throwable t) {
            MainActivity.say(L.s("importFail") + t);
            return null;
        }
        if (done.isEmpty()) { MainActivity.say(L.s("notCube") + displayName); return null; }
        MainActivity.say(L.s("imported") + android.text.TextUtils.join(", ", done));
        return done.get(0);
    }

    /** defer share handling until the window is attached (dialogs need a view root) */
    private void postShare(final android.content.Intent it) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() { public void run() {
            handleShare(it);
        }}, 600);
    }

    /** post-import question: create a custom film from the CC-200 template using this LUT? */
    private void askCreateFilm(final String cubeFile, final boolean fromSettings) {
        final boolean wasFromSettings = fromSettings;
        final String fname = cubeFile.contains(".") ? cubeFile.substring(0, cubeFile.lastIndexOf('.')) : cubeFile;
        java.io.File pf = new java.io.File(Films.PIPE, fname + ".properties");
        if (pf.exists()) { MainActivity.say(fname + ": " + L.s("filmExists")); return; }
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int fp2 = Ux.dp(2);
        box.setPadding(fp2, fp2, fp2, fp2);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(Ux.FACE);
        body.setPadding(Ux.dp(14), Ux.dp(16), Ux.dp(14), Ux.dp(14));
        TextView q = new TextView(this);
        q.setText(L.s("askCreateFilm") + "“" + fname + "”?");
        q.setTextColor(Ux.TXT);
        q.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        body.addView(q, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout rowB = new LinearLayout(this);
        rowB.setOrientation(LinearLayout.HORIZONTAL);
        rowB.setGravity(android.view.Gravity.RIGHT);
        Button no = new Button(this); Ux.styleButton(no); no.setText(L.s("btnCancel"));
        no.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); if (wasFromSettings) { showSettings(); preselectLut(fname); } }});
        rowB.addView(no, new LinearLayout.LayoutParams(-2, Ux.dp(34)));
        Button yes = new Button(this); Ux.styleButton(yes); yes.setText(L.s("btnOk"));
        yes.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            try {
                java.io.File tpl = new java.io.File(Films.PIPE, "CC-200.properties");
                String txt = new String(java.nio.file.Files.readAllBytes(tpl.toPath()), "UTF-8");
                txt = txt.replace("lut=CC-200.cube", "lut=" + fname + ".cube");
                txt = txt.replace("lut@1.file=CC-200.cube", "lut@1.file=" + fname + ".cube");
                java.io.File out = new java.io.File(Films.PIPE, fname + ".properties");
                java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
                fo.write(txt.getBytes("UTF-8"));
                fo.write(("\norigin=user\n").getBytes("UTF-8"));
                fo.close();
                Films.reload(fname);
                rebuildFilmSpinner(fname);   // new film appears in the dropdown immediately
                refreshSceneSpinner(sceneTag());
                MainActivity.say(fname + ": " + L.s("filmCreated"));
            } catch (Throwable t) { MainActivity.say(L.s("importFail") + t); }
            dlg.dismiss();
            if (wasFromSettings) { showSettings(); preselectLut(fname); }   // reopen refreshed, dropdown lands on the new LUT
        }});
        android.widget.LinearLayout.LayoutParams ylp = new LinearLayout.LayoutParams(-2, Ux.dp(34));
        ylp.leftMargin = Ux.dp(8);
        rowB.addView(yes, ylp);
        android.widget.LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(-1, -2);
        rbp.topMargin = Ux.dp(14);
        body.addView(rowB, rbp);
        Ux.themeTree(body);
        box.addView(body, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView ttl2 = new TextView(this); ttl2.setText(L.s("askCreateFilmTitle")); ttl2.setTextColor(0xFFFFFFFF);
        ttl2.getPaint().setFakeBoldText(true); ttl2.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        tb.addView(ttl2, new android.widget.LinearLayout.LayoutParams(0, -2, 1f));
        Button x2 = new Button(this); x2.setText("✕"); Ux.styleButton(x2); x2.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x2.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); if (wasFromSettings) { showSettings(); preselectLut(fname); } }});
        tb.addView(x2, new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34)));
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w2 = dlg.getWindow();
        if (w2 != null) {
            w2.getDecorView().setPadding(0, 0, 0, 0);
            w2.setBackgroundDrawable(Ux.frame98());
            w2.setLayout(Math.min(Ux.dp(360), getResources().getDisplayMetrics().widthPixels - Ux.dp(24)), -2);
        }
        showOwned(dlg);
    }

    /** put the settings dialog's LUT combobox on the given imported cube (bare name) */
    private void preselectLut(String bare) {
        Spinner sp = setLutSpin;
        if (sp == null || sp.getAdapter() == null) return;
        for (int i = 0; i < sp.getAdapter().getCount(); i++) {
            String it = String.valueOf(sp.getAdapter().getItem(i));
            if (bare.equals(it)) { sp.setSelection(i, true); break; }
        }
    }

    /** shared-intent entry: a .cube/.zip arrived from another app (e.g. QQ share) */
    private void handleShare(android.content.Intent it) {
        if (it == null) return;
        android.net.Uri u = it.getParcelableExtra(android.content.Intent.EXTRA_STREAM);
        if (u == null) {   // plain-text share with a path? ignore quietly
            return;
        }
        String name = null;
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(u, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int ci = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (ci >= 0) name = c.getString(ci);
            }
        } catch (Throwable ig) {} finally { if (c != null) c.close(); }
        final String cube = importLutStream(u, name);
        if (cube != null) askCreateFilm(cube, false);
    }

    /** worker thread: link camera -> pull new photos -> spy ingest each -> restore network */
    private void runLuma(String ssid, String pass, String film, int mode, String post, String wm, final Button go) {
        lumaProg(0);
        LumaClient.Progress pr = new LumaClient.Progress() {
            public void update(String s) { lumaSay(s); }
            public boolean cancelled() { return lumaCancel; }
            public void fileDone(final int done, final int total) {
                runOnUiThread(new Runnable() { public void run() {
                    if (lumaBar != null) { lumaBarMax = Math.max(1, total); lumaBar.setMax(lumaBarMax); lumaBar.setProgress(done); }
                    if (lumaCntView != null) lumaCntView.setText(done + " / " + total);
                }});
            }
        };
        final Button goF = go;
        final String[] doneMsg = new String[1];
        try {
            Object[] st = LumaClient.linkCamera(this, ssid, pass, pr);
            if (st == null) { lumaSay("FAIL: link"); return; }
            java.util.List<File> files;
            try {   // pull everything first, then drop the camera link immediately
                File tmp = new File("/sdcard/OpenFilm6K/.work/luma");   // own dir: never collides with camera uploads
                tmp.mkdirs();
                files = LumaClient.pull(this, pr, tmp);
            } finally {
                LumaClient.restore(this, st);
                lumaSay("NET RESTORED");
            }
            final String filmF = film, postF = post, wmF = wm;
            final int modeF = mode;
            for (final File f : files) {
                RenderQueue.submit("luma", new RenderQueue.Job() { public void run() throws Throwable {
                    if (lumaCancel) { f.delete(); lumaSay("CANCEL " + f.getName()); return; }
                    lumaSay("RENDER " + f.getName());
                    String r = Server.spyIngest(f, filmF, modeF, postF, wmF, "luma");
                    f.delete();
                    lumaSay(r != null && r.startsWith("OK") ? "OK " + f.getName() : "ERR " + r);
                }});
            }
            if (!files.isEmpty()) lumaProg(1000);
            doneMsg[0] = files.isEmpty() ? L.s("lumaNone") : L.s("lumaDone") + " " + files.size();
        } catch (Throwable t) {
            Engine.dbg("luma run: " + t);
            lumaSay("ERR " + t);
        } finally {
            lumaBusy = false;
            runOnUiThread(new Runnable() { public void run() { if (goF != null) { goF.setEnabled(true); goF.setAlpha(1f); } }});
        }
    }

    private void showSpy() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        spyDlg = dlg;
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);   // inside the raised bevel frame drawn by the window background
        box.setPadding(fp, fp, fp, fp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);
        // group: master switch (single writer of spy_on; the title-bar checkbox mirrors it)
        android.widget.FrameLayout eg = new android.widget.FrameLayout(this);
        LinearLayout egi = new LinearLayout(this);
        egi.setOrientation(LinearLayout.HORIZONTAL);
        egi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        egi.setBackground(new Ux.Etched());
        egi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        if (MainActivity.storageGranted(this)) {
            CheckBox en = new CheckBox(this);
            en.setText(L.s("spyEnable"));
            en.setButtonDrawable(Ux.checkbox98States(this));   // explicit: authentic 98.css pixel art
            en.setChecked(pf.getBoolean("spy_on", false));
            en.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    pf.edit().putBoolean("spy_on", v).commit();
                    refreshSpyBtn();
                    SpyWatcher.sync(getApplicationContext());
                }
            });
            egi.addView(en, new LinearLayout.LayoutParams(-2, -2));
        } else {
            // storage missing: spy mode cannot run — replace the enable checkbox with warning + grant
            android.widget.ImageView wi = new android.widget.ImageView(this);
            wi.setImageDrawable(Ux.warn98(this));
            egi.addView(wi, new LinearLayout.LayoutParams(-2, -2));
            TextView wmsg = new TextView(this);
            wmsg.setText(L.s("spyNeedPerm"));
            wmsg.setTextColor(Ux.TXT);
            wmsg.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1f);
            wlp.leftMargin = Ux.dp(6);
            egi.addView(wmsg, wlp);
            Button grant = new Button(this); Ux.styleButton(grant); grant.setText(L.s("spyGrant"));
            grant.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                MainActivity.requestStorage(EditorActivity.this);
            }});
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
            glp.leftMargin = Ux.dp(10);
            egi.addView(grant, glp);
        }
        Button spRe = reimportButton(L.s("spyReimport"), new Runnable() { public void run() {
            confirmAction(L.s("spyReimport"), L.s("reimportConfirm"), new Runnable() { public void run() {
                if (SpyWatcher.resetImported(getApplicationContext())) MainActivity.say(L.s("reimportCleared"));
                else MainActivity.say(L.s("reimportNoSpy"));
            }});
        }});
        TextView egl = new TextView(this); egl.setText(L.s("spyMode")); Ux.styleHeader(egl);
        eg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams egil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        egil.topMargin = Ux.dp(10);
        egi.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout.LayoutParams sprelp = new LinearLayout.LayoutParams(-2, Ux.dp(34));
        sprelp.leftMargin = Ux.dp(6);
        egi.addView(spRe, sprelp);
        Button spAdd = new Button(this);   // manual import: pick images from the system picker, run them through this pipeline
        spAdd.setText("+"); spAdd.setMinWidth(0); spAdd.setMinimumWidth(0); spAdd.setPadding(0, 0, 0, 0);
        spAdd.setContentDescription(L.s("btnImport"));
        spAdd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            it.setType("image/*");
            it.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true);
            try { startActivityForResult(it, 1004); } catch (Throwable e) { MainActivity.say("picker " + e); }
        }});
        LinearLayout.LayoutParams spalp = new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34));
        spalp.leftMargin = Ux.dp(4);
        egi.addView(spAdd, spalp);
        eg.addView(egi, egil);
        android.widget.FrameLayout.LayoutParams egll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        egll.leftMargin = Ux.dp(10);
        egll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        eg.addView(egl, egll);
        addGroup(body, eg);
        // group: film combobox — same choices as the main list, independent selection
        android.widget.FrameLayout fg = new android.widget.FrameLayout(this);
        LinearLayout fgi = new LinearLayout(this);
        fgi.setOrientation(LinearLayout.HORIZONTAL);
        fgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        fgi.setBackground(new Ux.Etched());
        fgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Spinner fsp = new Spinner(this);
        final java.util.List<String> films = filmChoices();
        StdSpinnerAdapter fsA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(films));
        fsA.spin = fsp;
        fsp.setAdapter(fsA);
        String curFilm = pf.getString("spy_film", selFilm());
        if (curFilm != null) for (int i = 0; i < films.size(); i++) if (films.get(i).equals(curFilm)) { fsp.setSelection(i); break; }
        fsp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= films.size()) return;
                String name = films.get(pos);
                if (DIV.equals(name)) return;   // divider sentinel row is not a film
                if (!name.equals(pf.getString("spy_film", null)))
                    pf.edit().putString("spy_film", name).commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout fspW = Ux.wrapSpinner(this, fsp);
        fgi.addView(fspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView fgl = new TextView(this); fgl.setText(L.s("spyFilm")); Ux.styleHeader(fgl);
        fg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams fgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        fgil.topMargin = Ux.dp(10);
        fg.addView(fgi, fgil);
        android.widget.FrameLayout.LayoutParams fgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        fgll.leftMargin = Ux.dp(10);
        fgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        fg.addView(fgl, fgll);
        addGroup(body, fg);
        // group: stamp/border mode — the camera's full C2 set (settings dialog hides white-card/collage)
        android.widget.FrameLayout sg = new android.widget.FrameLayout(this);
        LinearLayout sgi = new LinearLayout(this);
        sgi.setOrientation(LinearLayout.HORIZONTAL);
        sgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        sgi.setBackground(new Ux.Etched());
        sgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final java.util.List<Stamps.Entry> spyStamps = Stamps.list();   // custom cards first
        java.util.List<String> spyNames = new java.util.ArrayList<String>();
        for (Stamps.Entry e : spyStamps) spyNames.add(e.label);
        Spinner ssp = new Spinner(this);
        StdSpinnerAdapter ssA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(spyNames));
        applyDiv(ssA, spyNames);
        ssA.spin = ssp;
        ssp.setAdapter(ssA);
        ssp.setSelection(Stamps.indexFor(spyStamps, pf.getInt("spy_stamp", 0), pf.getString("spy_wm", "")));
        ssp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= spyStamps.size()) return;
                Stamps.Entry e = spyStamps.get(pos);
                if (Stamps.isDiv(e)) return;
                if (e.wmId != null) pf.edit().putInt("spy_stamp", 15).putString("spy_wm", e.wmId).commit();
                else pf.edit().putInt("spy_stamp", Integer.parseInt(e.code)).putString("spy_wm", "").commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout sspW = Ux.wrapSpinner(this, ssp);
        sgi.addView(sspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView sgl = new TextView(this); sgl.setText(L.s("spyStamp")); Ux.styleHeader(sgl);
        sg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams sgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        sgil.topMargin = Ux.dp(10);
        sg.addView(sgi, sgil);
        android.widget.FrameLayout.LayoutParams sgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        sgll.leftMargin = Ux.dp(10);
        sgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        sg.addView(sgl, sgll);
        addGroup(body, sg);
        // group: post-process (漏光/划痕/蒙尘), multi-select — applies to every arrived file (same pipeline as capture)
        android.widget.FrameLayout qg = new android.widget.FrameLayout(this);
        java.util.HashSet<String> spySel0 = new java.util.HashSet<String>();
        for (String c : pf.getString("spy_post", "").split(",")) if (c.trim().length() > 0) spySel0.add(c.trim());
        LinearLayout qgi = postSelector(spySel0, new PostSel() {
            public void changed(java.util.LinkedHashSet<String> s3) {
                java.util.ArrayList<String> l2 = new java.util.ArrayList<String>(s3);
                java.util.Collections.sort(l2);
                StringBuilder sb2 = new StringBuilder();
                for (String c : l2) { if (sb2.length() > 0) sb2.append(','); sb2.append(c); }
                pf.edit().putString("spy_post", sb2.toString()).commit();
            }
        });
        TextView qgl = new TextView(this); qgl.setText(L.s("ppLabel")); Ux.styleHeader(qgl);
        qg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams qil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        qil.topMargin = Ux.dp(10);
        qg.addView(qgi, qil);
        android.widget.FrameLayout.LayoutParams qll2 = new android.widget.FrameLayout.LayoutParams(-2, -2);
        qll2.leftMargin = Ux.dp(10);
        qll2.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        qg.addView(qgl, qll2);
        addGroup(body, qg);
        // group: watched dirs — the same [+|spinner|✕] row as the settings import groups; + opens the system folder picker
        android.widget.FrameLayout dg = new android.widget.FrameLayout(this);
        LinearLayout dgv = new LinearLayout(this);   // the etched box wraps both the row and the camera shortcut line
        dgv.setOrientation(LinearLayout.VERTICAL);
        dgv.setBackground(new Ux.Etched());
        dgv.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        LinearLayout dgi = new LinearLayout(this);
        dgi.setOrientation(LinearLayout.HORIZONTAL);
        dgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button addDir = new Button(this); addDir.setText("+"); addDir.setMinWidth(0); addDir.setMinimumWidth(0); addDir.setPadding(0, 0, 0, 0);
        addDir.setContentDescription(L.s("btnImport"));
        addDir.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE);
            try { startActivityForResult(it, 1003); } catch (Throwable e) { MainActivity.say("picker " + e); }
        }});
        dgi.addView(addDir, new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34)));
        final TextView camAdd = new TextView(this);
        camAdd.setText(L.s("spyAddCamPath"));
        final TextView labAdd = new TextView(this);
        labAdd.setText(L.s("spyAddLabPath"));
        camAdd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        camAdd.setTextColor(0xFF0000EE);
        camAdd.getPaint().setUnderlineText(true);
        camAdd.setClickable(true);
        labAdd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        labAdd.setTextColor(0xFF0000EE);
        labAdd.getPaint().setUnderlineText(true);
        labAdd.setClickable(true);
        spyDirSpin = new Spinner(this);
        final Runnable[] refill = new Runnable[1];
        refill[0] = new Runnable() { public void run() {
            java.util.ArrayList<String> dirs = spyDirs(pf);
            if (dirs.isEmpty()) dirs.add(L.s("noneItem"));
            StdSpinnerAdapter da = new StdSpinnerAdapter(EditorActivity.this, dirs) {
                @Override String label(String s) {   // full paths are unreadable: show the final directory name only
                    int c = s.lastIndexOf('/');
                    return c >= 0 ? s.substring(c + 1) : s;
                }
            };
            da.spin = spyDirSpin;
            spyDirSpin.setAdapter(da);
            camAdd.setVisibility(hasCamDir(spyDirs(pf)) ? View.GONE : View.VISIBLE);   // stays in sync on add/remove/rebuild
            if (labAdd != null) labAdd.setVisibility(hasLabDir(spyDirs(pf)) ? View.GONE : View.VISIBLE);
        }};
        refill[0].run();
        android.widget.FrameLayout dspW = Ux.wrapSpinner(this, spyDirSpin);
        dgi.addView(dspW, new android.widget.LinearLayout.LayoutParams(0, Ux.dp(38), 1f));
        Button delDir = new Button(this); delDir.setText("✕"); delDir.setMinWidth(0); delDir.setMinimumWidth(0); delDir.setPadding(0, 0, 0, 0);
        delDir.setContentDescription(L.s("btnDelete"));
        delDir.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Object it = spyDirSpin.getSelectedItem();
            if (it == null || it.toString().equals(L.s("noneItem"))) { MainActivity.say(L.s("noDelTarget")); return; }
            java.util.ArrayList<String> l2 = spyDirs(pf); l2.remove(it.toString());
            pf.edit().putString("spy_dirs", android.text.TextUtils.join("\n", l2)).commit();
            refill[0].run();
        }});
        android.widget.LinearLayout.LayoutParams ddlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34));
        ddlp.leftMargin = Ux.dp(4);
        dgi.addView(delDir, ddlp);
        TextView dgl2 = new TextView(this); dgl2.setText(L.s("spyDirs")); Ux.styleHeader(dgl2);
        dgv.addView(dgi, new LinearLayout.LayoutParams(-1, -2));
        camAdd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            java.util.ArrayList<String> l2 = spyDirs(pf);
            if (!hasCamDir(l2)) {
                l2.add(CAM_DIR);
                pf.edit().putString("spy_dirs", android.text.TextUtils.join("\n", l2)).commit();
            }
            refill[0].run();
            camAdd.setVisibility(View.GONE);
        }});
        labAdd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            java.util.ArrayList<String> l2 = spyDirs(pf);
            if (!hasLabDir(l2)) {
                l2.add(LAB_DIR);
                pf.edit().putString("spy_dirs", android.text.TextUtils.join("\n", l2)).commit();
            }
            refill[0].run();
            labAdd.setVisibility(View.GONE);
        }});
        LinearLayout.LayoutParams calp = new LinearLayout.LayoutParams(-2, -2);   // inside the etched box, under the row
        calp.topMargin = Ux.dp(6);
        dgv.addView(camAdd, calp);
        labAdd.setLayoutParams(calp);
        dgv.addView(labAdd);
        dg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams dgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        dgil.topMargin = Ux.dp(10);
        dg.addView(dgv, dgil);
        android.widget.FrameLayout.LayoutParams dgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        dgll.leftMargin = Ux.dp(10);
        dgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        dg.addView(dgl2, dgll);
        addGroup(body, dg);
        Ux.themeTree(body);   // theme BEFORE mounting the title bar: themeTree would recolor the white title text
        camAdd.setTextColor(0xFF0000EE);   // themeTree repaints TextViews with TXT; keep the link blue + underlined
        camAdd.getPaint().setUnderlineText(true);
        labAdd.setTextColor(0xFF0000EE);
        labAdd.getPaint().setUnderlineText(true);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ux.FACE);
        sv.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2));
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView tico = new TextView(this); tico.setText("\uD83D\uDD75\uFE0F"); tico.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(18)); tico.setTextColor(0xFF000000);   // same glyph as the title-bar button
        tico.setGravity(android.view.Gravity.CENTER);
        tb.addView(tico, new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView ttl = new TextView(this); ttl.setText(L.s("spyMode")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        android.widget.LinearLayout.LayoutParams ttlp = new android.widget.LinearLayout.LayoutParams(0, -2, 1f);
        ttlp.leftMargin = Ux.dp(6);
        tb.addView(ttl, ttlp);
        Button x = new Button(this); x.setText("✕");
        Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            int wp2 = Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24));
            body.measure(android.view.View.MeasureSpec.makeMeasureSpec(wp2, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
            int maxH2 = (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
            w.setLayout(wp2, Math.min(maxH2, body.getMeasuredHeight() + Ux.dp(64)));
        }
        showOwned(dlg);
    }


    private String rewindAutoLabel(String film) {
        if (film == null) return "FILM";
        String s = film.toUpperCase(java.util.Locale.US).replaceAll("[^A-Z0-9_. -]", "-").replace(' ', '-').trim();
        if (s.length() == 0) s = "FILM";
        return s.length() > 10 ? s.substring(0, 10) : s;
    }

    private String rewindUniqueLabel(String base, int idx, android.content.SharedPreferences pf) {
        String b = base;
        int n = 2;
        while (true) {
            boolean dup = false;
            for (int j = 0; j < 3; j++) {
                if (j == idx) continue;
                String o = pf.getString("rewind_label" + (j + 1), "");
                if (o != null && o.equalsIgnoreCase(b)) { dup = true; break; }
            }
            if (!dup) return b;
            String suf = "-" + n++;
            b = suf.length() >= b.length() ? suf : b.substring(0, 10 - suf.length()) + suf;
        }
    }

    /** short (8 char) label for a custom card inside the C1-C3 summary */
    private void bindRewindSlot(final LinearLayout host, final android.content.SharedPreferences pf,
                                final int idx, final TextView summary) {
        host.removeAllViews();
        final int n = idx + 1;
        RewindSync.ensureDefaults();
        final java.util.List<String> films = filmChoices();
        if (films.isEmpty()) films.add("LK-200");
        String fv = pf.getString("rewind_film" + n, "");
        if (fv == null || fv.length() == 0 || DIV.equals(fv)) {
            fv = RewindSync.defaultFilm(idx);
            if (!films.contains(fv)) {
                for (String x : films) if (!DIV.equals(x)) { fv = x; break; }
            }
            if (fv == null) fv = "CC-200";
            pf.edit().putString("rewind_film" + n, fv).commit();
        }
        LinearLayout frow = new LinearLayout(this);
        frow.setOrientation(LinearLayout.HORIZONTAL);
        frow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView fl = new TextView(this);
        fl.setText(L.s("spyFilm"));
        fl.setTextColor(Ux.TXT);
        fl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
        frow.addView(fl, new LinearLayout.LayoutParams(0, -2, 0.40f));
        final android.widget.Spinner fsp = new android.widget.Spinner(this);
        StdSpinnerAdapter fa = new CompactSpinnerAdapter(this, new java.util.ArrayList<String>(films));
        fa.spin = fsp;
        applyDiv(fa, films);
        fsp.setAdapter(fa);
        int fsel = -1;
        for (int i = 0; i < films.size(); i++) if (films.get(i).equals(fv)) { fsel = i; break; }
        if (fsel < 0) for (int i = 0; i < films.size(); i++) if (!DIV.equals(films.get(i))) { fsel = i; break; }
        fsp.setSelection(Math.max(0, fsel));
        fsp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= films.size() || DIV.equals(films.get(pos))) return;
                pf.edit().putString("rewind_film" + n, films.get(pos)).commit();
                summary.setText(RewindSync.slotLabel(idx));
                scheduleRewindPush();
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        android.widget.FrameLayout fwrap = Ux.wrapSpinner(this, fsp);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, -2, 0.60f);
        flp.leftMargin = Ux.dp(6);
        frow.addView(fwrap, flp);
        host.addView(frow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout srow = new LinearLayout(this);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        srow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView sl = new TextView(this);
        sl.setText(L.s("spyStamp"));
        sl.setTextColor(Ux.TXT);
        sl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
        srow.addView(sl, new LinearLayout.LayoutParams(0, -2, 0.40f));
        final java.util.List<Stamps.Entry> sts = Stamps.list();   // custom watermark cards first
        final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
        for (Stamps.Entry e : sts) names.add(e.label);
        final android.widget.Spinner ssp = new android.widget.Spinner(this);
        StdSpinnerAdapter sa2 = new CompactSpinnerAdapter(this, names);
        applyDiv(sa2, names);
        sa2.spin = ssp;
        ssp.setAdapter(sa2);
        int cur = pf.getInt("rewind_stamp" + n, n - 1);
        ssp.setSelection(Stamps.indexFor(sts, cur, pf.getString("rewind_wm" + n, "")));
        ssp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= sts.size()) return;
                Stamps.Entry en = sts.get(pos);
                if (Stamps.isDiv(en)) return;
                int code = en.wmId == null ? Integer.valueOf(en.code) : 0;   // host-side card, no stock code
                pf.edit().putInt("rewind_stamp" + n, code)
                        .putString("rewind_wm" + n, en.wmId == null ? "" : en.wmId).commit();
                summary.setText(RewindSync.slotLabel(idx));
                scheduleRewindPush();
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        android.widget.FrameLayout swrap = Ux.wrapSpinner(this, ssp);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 0.60f);
        slp.leftMargin = Ux.dp(6);
        srow.addView(swrap, slp);
        LinearLayout.LayoutParams srowp = new LinearLayout.LayoutParams(-1, -2);
        srowp.topMargin = Ux.dp(6);
        host.addView(srow, srowp);

        TextView ph = new TextView(this);
        ph.setText(L.s("ppLabel"));
        ph.setTextColor(Ux.TXT);
        ph.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        LinearLayout.LayoutParams php = new LinearLayout.LayoutParams(-1, -2);
        php.topMargin = Ux.dp(6);
        host.addView(ph, php);

        java.util.HashSet<String> sel0 = new java.util.HashSet<String>();
        for (String c : pf.getString("rewind_post" + n, "").split(",")) if (c.trim().length() > 0) sel0.add(c.trim());
        android.widget.LinearLayout qgi = postSelector(sel0, new PostSel() {
            public void changed(java.util.LinkedHashSet<String> sel) {
                java.util.ArrayList<String> l2 = new java.util.ArrayList<String>(sel);
                java.util.Collections.sort(l2);
                StringBuilder sb = new StringBuilder();
                for (String c : l2) { if (sb.length() > 0) sb.append(','); sb.append(c); }
                pf.edit().putString("rewind_post" + n, sb.toString()).commit();
                summary.setText(RewindSync.slotLabel(idx));
                scheduleRewindPush();
            }
        });
        qgi.setBackground(null);
        qgi.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.topMargin = Ux.dp(6);
        host.addView(qgi, qlp);
        summary.setText(RewindSync.slotLabel(idx));
        Ux.themeTree(host);
    }

    /** Compact Win98-style spinner for the Rewind dialog only: 34dp body, small arrow. */
    private android.widget.FrameLayout wrapRewindSpinner(final android.widget.Spinner sp) {
        return wrapRewindSpinner(sp, Ux.dp(24));
    }

    private android.widget.FrameLayout wrapRewindSpinner(final android.widget.Spinner sp, int arrowPx) {
        return Ux.wrapCompactCombo(this, sp, arrowPx);
    }

    private void styleRewindSpinner(android.widget.Spinner sp) {
        sp.setBackground(null);
        sp.setPadding(Ux.dp(6), 0, Ux.dp(42), 0);
        sp.setPopupBackgroundDrawable(Ux.popup98());
        sp.setDropDownVerticalOffset(Ux.dp(34));
        sp.setMinimumHeight(0);
        if (sp.getParent() instanceof android.widget.FrameLayout)
            ((android.widget.FrameLayout) sp.getParent()).setBackground(Ux.sunkenField());
    }

    // ---- Rewind mode dialog (PS135): 3 film slots + 3 stamp/post combos + camera sync ----
    /** small win98 button for the re-import action */
    private Button reimportButton(String label, final Runnable action) {
        Button b = new Button(this);
        Ux.styleButton(b);
        b.setText(label);
        b.setPadding(Ux.dp(10), 0, Ux.dp(10), 0);
        b.setOnClickListener(new android.view.View.OnClickListener() { public void onClick(android.view.View v) { action.run(); }});
        return b;
    }

    /** win98 confirm box: message + OK/Cancel; OK runs the action */
    private void confirmAction(String title, String msg, final Runnable action) {
        final android.app.Dialog[] dh = new android.app.Dialog[1];
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(R.drawable.warn32);
        row.addView(iv, new LinearLayout.LayoutParams(Ux.dp(32), Ux.dp(32)));
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        tv.setTextColor(Ux.TXT);
        tv.setPadding(Ux.dp(12), 0, 0, 0);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout rowBtn = new LinearLayout(this);
        Button ok = new Button(this); Ux.styleButton(ok); ok.setText(L.s("btnOk"));
        ok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (dh[0] != null) dh[0].dismiss();
            action.run();
        }});
        Button cancel = new Button(this); Ux.styleButton(cancel); cancel.setText(L.s("btnCancel"));
        cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (dh[0] != null) dh[0].dismiss();
        }});
        rowBtn.addView(ok, new LinearLayout.LayoutParams(0, Ux.dp(38), 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, Ux.dp(38), 1f);
        clp.leftMargin = Ux.dp(8);
        rowBtn.addView(cancel, clp);
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(-1, -2);
        rbp.topMargin = Ux.dp(16);
        body.addView(rowBtn, rbp);
        dh[0] = MainActivity.winDlg(this, title, body, true);
        dh[0].show();
    }

    private void showRewind() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);
        box.setPadding(fp, fp, fp, fp);
        box.setBackgroundColor(Ux.FACE);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);

        // group: master switch
        android.widget.FrameLayout eg = new android.widget.FrameLayout(this);
        LinearLayout egi = new LinearLayout(this);
        egi.setOrientation(LinearLayout.HORIZONTAL);
        egi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        egi.setBackground(new Ux.Etched());
        egi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        CheckBox en = new CheckBox(this);
        en.setText(L.s("rewindEnable"));
        en.setButtonDrawable(Ux.checkbox98States(this));
        en.setChecked(pf.getBoolean("rewind_on", false));
        en.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                pf.edit().putBoolean("rewind_on", v).commit();
                refreshRewindBtn();
                RewindSync.sync(getApplicationContext());
            }
        });
        egi.addView(en, new LinearLayout.LayoutParams(-2, -2));
        Button reBtn = reimportButton(L.s("rewindReimport"), new Runnable() { public void run() {
            confirmAction(L.s("rewindReimport"), L.s("reimportConfirm"), new Runnable() { public void run() {
                RewindSync.resetImported(getApplicationContext());
                RewindSync.sync(getApplicationContext());
                MainActivity.say(L.s("rewindReimportDone"));
            }});
        }});
        TextView egl = new TextView(this); egl.setText(L.s("rewindMode")); Ux.styleHeader(egl);
        eg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams egil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        egil.topMargin = Ux.dp(10);
        egi.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout.LayoutParams relp = new LinearLayout.LayoutParams(-2, Ux.dp(34));
        relp.leftMargin = Ux.dp(6);
        egi.addView(reBtn, relp);
        Button rwAdd = new Button(this);   // manual Rewind import: strict camera filenames, rewind colour alignment
        rwAdd.setText("+"); rwAdd.setMinWidth(0); rwAdd.setMinimumWidth(0); rwAdd.setPadding(0, 0, 0, 0);
        rwAdd.setContentDescription(L.s("btnImport"));
        rwAdd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            it.setType("image/*");
            it.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true);
            try { startActivityForResult(it, 1005); } catch (Throwable e) { MainActivity.say("picker " + e); }
        }});
        LinearLayout.LayoutParams rwalp = new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34));
        rwalp.leftMargin = Ux.dp(4);
        egi.addView(rwAdd, rwalp);
        eg.addView(egi, egil);
        android.widget.FrameLayout.LayoutParams egll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        egll.leftMargin = Ux.dp(10);
        egll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        eg.addView(egl, egll);
        addGroup(body, eg);

        // one group: film / frame / post, with the C1-C3 switcher on its border
        final java.util.List<String> films = filmChoices();
        films.remove(DIV);
        if (films.isEmpty()) films.add("LK-200");
        if (!pf.contains("rewind_stamp1")) {
            pf.edit()
                    .putInt("rewind_stamp1", 0).putString("rewind_post1", "").putString("rewind_combo_label1", "N")
                    .putInt("rewind_stamp2", 0).putString("rewind_post2", "").putString("rewind_combo_label2", "N")
                    .putInt("rewind_stamp3", 0).putString("rewind_post3", "").putString("rewind_combo_label3", "N")
                    .commit();
        }
        final android.widget.FrameLayout rg = new android.widget.FrameLayout(this);
        LinearLayout rgi = new LinearLayout(this);
        rgi.setOrientation(LinearLayout.VERTICAL);
        rgi.setBackground(new Ux.Etched());
        rgi.setPadding(Ux.dp(8), Ux.dp(24), Ux.dp(8), Ux.dp(8));
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        rgi.addView(content, new LinearLayout.LayoutParams(-1, -2));
        final TextView summary = new TextView(this);
        summary.setTextColor(Ux.TXT);
        summary.setTypeface(android.graphics.Typeface.MONOSPACE);
        summary.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
        summary.setSingleLine(true);
        summary.setGravity(android.view.Gravity.CENTER);
        summary.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams sump = new LinearLayout.LayoutParams(-1, -2);
        sump.topMargin = Ux.dp(4);
        rgi.addView(summary, sump);

        final int[] slot = {0};
        final android.widget.Spinner slotSp = new android.widget.Spinner(this);
        StdSpinnerAdapter sa = new CompactSpinnerAdapter(this, new java.util.ArrayList<String>(
                java.util.Arrays.asList("C1", "C2", "C3")));
        sa.spin = slotSp;
        slotSp.setAdapter(sa);
        slotSp.setSelection(0);
        Button left = new Button(this); Ux.styleButton(left); left.setText("◀");
        Button right = new Button(this); Ux.styleButton(right); right.setText("▶");
        LinearLayout slotBar = new LinearLayout(this);
        slotBar.setOrientation(LinearLayout.HORIZONTAL);
        slotBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        slotBar.addView(left, new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38)));
        android.widget.FrameLayout slotWrap = wrapRewindSpinner(slotSp, Ux.dp(38));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(Ux.dp(92), Ux.dp(30));
        swlp.leftMargin = 0; swlp.rightMargin = 0;
        slotBar.addView(slotWrap, swlp);
        slotBar.addView(right, new LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38)));
        android.widget.FrameLayout.LayoutParams sblp = new android.widget.FrameLayout.LayoutParams(-2, -2);
        sblp.gravity = android.view.Gravity.RIGHT;
        sblp.rightMargin = Ux.dp(10);
        sblp.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());

        TextView rgl = new TextView(this); rgl.setText(L.s("rewindGroup")); Ux.styleHeader(rgl);
        rg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams rgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        rgil.topMargin = Ux.dp(21);
        rg.addView(rgi, rgil);
        android.widget.FrameLayout.LayoutParams rgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        rgll.leftMargin = Ux.dp(10);
        rgll.topMargin = Ux.dp(21) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        rg.addView(rgl, rgll);
        rg.addView(slotBar, sblp);
        addGroup(body, rg);
        // group: color alignment — maps the Rewindpix rendering toward the Sony reference,
        // applied right after denoise and before any post / film grading.
        // slider row built exactly like WatermarkActivity.num(): - [slider] + value; 0 = off.
        android.widget.FrameLayout cag = new android.widget.FrameLayout(this);
        LinearLayout cagi = new LinearLayout(this);
        cagi.setOrientation(LinearLayout.VERTICAL);
        cagi.setBackground(new Ux.Etched());
        cagi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        LinearLayout caRow = new LinearLayout(this);
        caRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView caLb = new TextView(this);
        caLb.setText(L.s("caStrength"));
        caLb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY));
        caLb.setTextColor(Ux.TXT);
        caLb.setPadding(0, Ux.dp(4), 0, Ux.dp(2));
        caRow.addView(caLb, new LinearLayout.LayoutParams(Ux.dp(80), -2));
        Button caMinus = new Button(this); caMinus.setText("\u2212");
        caMinus.setMinWidth(0); caMinus.setMinimumWidth(0); caMinus.setPadding(0, 0, 0, 0);
        caRow.addView(caMinus, new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34)));
        final android.widget.SeekBar caSk = new android.widget.SeekBar(this);
        caSk.setMax(100);
        caSk.setThumb(Ux.thumb98());
        caSk.setProgress(Math.round(pf.getFloat("ca_strength", 1f) * 100f));
        LinearLayout.LayoutParams caslp = new LinearLayout.LayoutParams(0, Ux.dp(34), 1f);
        caslp.leftMargin = Ux.dp(6);
        caRow.addView(caSk, caslp);
        Button caPlus = new Button(this); caPlus.setText("+");
        caPlus.setMinWidth(0); caPlus.setMinimumWidth(0); caPlus.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams caplp = new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        caplp.leftMargin = Ux.dp(6);
        caRow.addView(caPlus, caplp);
        final TextView caVal = new TextView(this);
        caVal.setTypeface(Ux.seg(this));
        caVal.setLetterSpacing(0.25f);
        caVal.getPaint().setFakeBoldText(true);
        caVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(13));
        caVal.setGravity(android.view.Gravity.RIGHT);
        caVal.setSingleLine(true);
        caVal.setMinWidth(Ux.dp(56));
        LinearLayout.LayoutParams cavlp = new LinearLayout.LayoutParams(-2, -2);
        cavlp.leftMargin = Ux.dp(6);
        caRow.addView(caVal, cavlp);
        final Runnable caShow = new Runnable() { public void run() {
            caVal.setText(String.format(java.util.Locale.US, "%d%%", Math.round(pf.getFloat("ca_strength", 1f) * 100f)));
        }};
        caShow.run();
        caSk.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                pf.edit().putFloat("ca_strength", v / 100f).commit();
                caShow.run();
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });
        caMinus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { caSk.setProgress(Math.max(0, caSk.getProgress() - 1)); }
        });
        caPlus.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) { caSk.setProgress(Math.min(caSk.getMax(), caSk.getProgress() + 1)); }
        });
        cagi.addView(caRow, new LinearLayout.LayoutParams(-1, -2));
        TextView cagl = new TextView(this); cagl.setText(L.s("caGroup")); Ux.styleHeader(cagl);
        cag.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams cagil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        cagil.topMargin = Ux.dp(10);
        cag.addView(cagi, cagil);
        android.widget.FrameLayout.LayoutParams cagll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        cagll.leftMargin = Ux.dp(10);
        cagll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        cag.addView(cagl, cagll);
        addGroup(body, cag);


        final Runnable showSlot = new Runnable() { public void run() {
            bindRewindSlot(content, pf, slot[0], summary);
        }};
        left.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            slot[0] = (slot[0] + 2) % 3; slotSp.setSelection(slot[0]);
        }});
        right.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            slot[0] = (slot[0] + 1) % 3; slotSp.setSelection(slot[0]);
        }});
        slotSp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                slot[0] = pos; showSlot.run();
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        bindRewindSlot(content, pf, 0, summary);

        // group: one-line camera/status + transfer progress
        android.widget.FrameLayout ig = new android.widget.FrameLayout(this);
        LinearLayout igv = new LinearLayout(this);
        igv.setOrientation(LinearLayout.VERTICAL);
        igv.setBackground(new Ux.Etched());
        igv.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final android.widget.TextView st = new android.widget.TextView(this);
        st.setText(RewindSync.statusLine());
        st.setTextColor(Ux.TXT);
        st.setTypeface(android.graphics.Typeface.MONOSPACE);
        st.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 1));
        st.setSingleLine(true);
        st.setEllipsize(android.text.TextUtils.TruncateAt.END);
        igv.addView(st, new LinearLayout.LayoutParams(-1, -2));
        final Ux.Progress98 pb = new Ux.Progress98(this);
        pb.setMax(1);
        pb.setProgress(0);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(-1, Ux.dp(18));
        pbp.topMargin = Ux.dp(8);
        igv.addView(pb, pbp);
        final android.widget.TextView prog = new android.widget.TextView(this);
        prog.setTextColor(Ux.TXT);
        prog.setTypeface(android.graphics.Typeface.MONOSPACE);
        prog.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY - 2));
        prog.setSingleLine(true);
        prog.setEllipsize(android.text.TextUtils.TruncateAt.END);
        prog.setText("0 / 0");
        LinearLayout.LayoutParams progP = new LinearLayout.LayoutParams(-1, -2);
        progP.topMargin = Ux.dp(4);
        igv.addView(prog, progP);
        TextView igl = new TextView(this); igl.setText(L.s("rewindCamera")); Ux.styleHeader(igl);
        ig.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams igil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        igil.topMargin = Ux.dp(10);
        ig.addView(igv, igil);
        android.widget.FrameLayout.LayoutParams igll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        igll.leftMargin = Ux.dp(10);
        igll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        ig.addView(igl, igll);
        addGroup(body, ig);

        Ux.themeTree(body);
        styleRewindSpinner(slotSp);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Ux.FACE);
        sv.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2));
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView tico = new TextView(this); tico.setText("\uD83C\uDF9E\uFE0F"); tico.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(18)); tico.setTextColor(0xFF000000);
        tico.setGravity(android.view.Gravity.CENTER);
        tb.addView(tico, new LinearLayout.LayoutParams(-2, -2));
        TextView ttl = new TextView(this); ttl.setText(L.s("rewindMode")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        android.widget.LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(0, -2, 1f);
        ttlp.leftMargin = Ux.dp(6);
        tb.addView(ttl, ttlp);
        Button x = new Button(this); x.setText("\u2715"); Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(Ux.dp(34), Ux.dp(34));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            int wp = Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24));
            int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
            body.measure(android.view.View.MeasureSpec.makeMeasureSpec(wp, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
            int hp = Math.min(maxH, body.getMeasuredHeight() + Ux.dp(64));
            w.setLayout(wp, Math.max(Ux.dp(280), hp));
        }
        showOwned(dlg);
        final android.os.Handler h = new android.os.Handler();
        final Runnable tick = new Runnable() { public void run() {
            if (!dlg.isShowing()) return;
            st.setText(RewindSync.statusLine());
            int[] p = RewindSync.progress();
            pb.setMax(Math.max(1, p[1]));
            pb.setProgress(p[0]);
            String name = RewindSync.progressName();
            prog.setText(p[0] + " / " + p[1] + (name.length() == 0 ? "" : "  " + name));
            h.postDelayed(this, 1000);
        }};
        h.postDelayed(tick, 1000);
    }

    // ---- FTP mode dialog: master switch + film/stamp/post pickers + connection info ----
    private void showFtp() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.setCanceledOnTouchOutside(false);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        final android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        int fp = Ux.dp(2);
        box.setPadding(fp, fp, fp, fp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setBackgroundColor(Ux.FACE);
        int bp = Ux.dp(10);
        body.setPadding(bp, bp, bp, bp);

        // group: master switch (single writer of ftp_on)
        android.widget.FrameLayout eg = new android.widget.FrameLayout(this);
        LinearLayout egi = new LinearLayout(this);
        egi.setOrientation(LinearLayout.HORIZONTAL);
        egi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        egi.setBackground(new Ux.Etched());
        egi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        CheckBox en = new CheckBox(this);
        en.setText(L.s("ftpEnable"));
        en.setButtonDrawable(Ux.checkbox98States(this));
        en.setChecked(pf.getBoolean("ftp_on", false));
        en.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                pf.edit().putBoolean("ftp_on", v).commit();
                refreshFtpBtn();
                FtpServer.sync(getApplicationContext());
            }
        });
        egi.addView(en, new LinearLayout.LayoutParams(-2, -2));
        TextView egl = new TextView(this); egl.setText(L.s("ftpMode")); Ux.styleHeader(egl);
        eg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams egil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        egil.topMargin = Ux.dp(10);
        eg.addView(egi, egil);
        android.widget.FrameLayout.LayoutParams egll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        egll.leftMargin = Ux.dp(10);
        egll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        eg.addView(egl, egll);
        addGroup(body, eg);

        // group: film combobox
        android.widget.FrameLayout fg = new android.widget.FrameLayout(this);
        LinearLayout fgi = new LinearLayout(this);
        fgi.setOrientation(LinearLayout.HORIZONTAL);
        fgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        fgi.setBackground(new Ux.Etched());
        fgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        Spinner fsp = new Spinner(this);
        final java.util.List<String> films = filmChoices();
        StdSpinnerAdapter fsA = new StdSpinnerAdapter(this, new java.util.ArrayList<String>(films));
        fsA.spin = fsp;
        fsp.setAdapter(fsA);
        String curFilm = pf.getString("ftp_film", selFilm());
        if (curFilm != null) for (int i = 0; i < films.size(); i++) if (films.get(i).equals(curFilm)) { fsp.setSelection(i); break; }
        fsp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= films.size()) return;
                String name = films.get(pos);
                if (DIV.equals(name)) return;
                if (!name.equals(pf.getString("ftp_film", null)))
                    pf.edit().putString("ftp_film", name).commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout fspW = Ux.wrapSpinner(this, fsp);
        fgi.addView(fspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView fgl = new TextView(this); fgl.setText(L.s("spyFilm")); Ux.styleHeader(fgl);
        fg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams fgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        fgil.topMargin = Ux.dp(10);
        fg.addView(fgi, fgil);
        android.widget.FrameLayout.LayoutParams fgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        fgll.leftMargin = Ux.dp(10);
        fgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        fg.addView(fgl, fgll);
        addGroup(body, fg);

        // group: stamp/border mode
        android.widget.FrameLayout sg = new android.widget.FrameLayout(this);
        LinearLayout sgi = new LinearLayout(this);
        sgi.setOrientation(LinearLayout.HORIZONTAL);
        sgi.setGravity(android.view.Gravity.CENTER_VERTICAL);
        sgi.setBackground(new Ux.Etched());
        sgi.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        final java.util.List<Stamps.Entry> ftpStamps = Stamps.list();   // custom cards first
        java.util.ArrayList<String> ftpNames = new java.util.ArrayList<String>();
        for (Stamps.Entry e : ftpStamps) ftpNames.add(e.label);
        Spinner ssp = new Spinner(this);
        StdSpinnerAdapter ssA = new StdSpinnerAdapter(this, ftpNames);
        applyDiv(ssA, ftpNames);
        ssA.spin = ssp;
        ssp.setAdapter(ssA);
        ssp.setSelection(Stamps.indexFor(ftpStamps, pf.getInt("ftp_stamp", 0), pf.getString("ftp_wm", "")));
        ssp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < 0 || pos >= ftpStamps.size()) return;
                Stamps.Entry e = ftpStamps.get(pos);
                if (Stamps.isDiv(e)) return;
                int code = e.wmId == null ? Integer.valueOf(e.code) : 0;
                String wm = e.wmId == null ? "" : e.wmId;
                boolean same = code == pf.getInt("ftp_stamp", 0) && wm.equals(pf.getString("ftp_wm", ""));
                if (!same) pf.edit().putInt("ftp_stamp", code).putString("ftp_wm", wm).commit();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        android.widget.FrameLayout sspW = Ux.wrapSpinner(this, ssp);
        sgi.addView(sspW, new LinearLayout.LayoutParams(-1, Ux.dp(38)));
        TextView sgl = new TextView(this); sgl.setText(L.s("spyStamp")); Ux.styleHeader(sgl);
        sg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams sgil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        sgil.topMargin = Ux.dp(10);
        sg.addView(sgi, sgil);
        android.widget.FrameLayout.LayoutParams sgll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        sgll.leftMargin = Ux.dp(10);
        sgll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        sg.addView(sgl, sgll);
        addGroup(body, sg);

        // group: post-process, multi-select
        android.widget.FrameLayout qg = new android.widget.FrameLayout(this);
        java.util.HashSet<String> sel0 = new java.util.HashSet<String>();
        for (String c : pf.getString("ftp_post", "").split(",")) if (c.trim().length() > 0) sel0.add(c.trim());
        LinearLayout qgi = postSelector(sel0, new PostSel() {
            public void changed(java.util.LinkedHashSet<String> s3) {
                java.util.ArrayList<String> l2 = new java.util.ArrayList<String>(s3);
                java.util.Collections.sort(l2);
                StringBuilder sb2 = new StringBuilder();
                for (String c : l2) { if (sb2.length() > 0) sb2.append(','); sb2.append(c); }
                pf.edit().putString("ftp_post", sb2.toString()).commit();
            }
        });
        TextView qgl = new TextView(this); qgl.setText(L.s("ppLabel")); Ux.styleHeader(qgl);
        qg.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams qil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        qil.topMargin = Ux.dp(10);
        qg.addView(qgi, qil);
        android.widget.FrameLayout.LayoutParams qll2 = new android.widget.FrameLayout.LayoutParams(-2, -2);
        qll2.leftMargin = Ux.dp(10);
        qll2.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        qg.addView(qgl, qll2);
        addGroup(body, qg);

        // group: connection info (replaces the watched-folder row of spy mode)
        android.widget.FrameLayout ig = new android.widget.FrameLayout(this);
        LinearLayout igv = new LinearLayout(this);
        igv.setOrientation(LinearLayout.VERTICAL);
        igv.setBackground(new Ux.Etched());
        igv.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        LinearLayout irow = new LinearLayout(this);
        irow.setOrientation(LinearLayout.HORIZONTAL);
        irow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        final TextView info = new TextView(this);
        info.setText(FtpServer.infoText());
        info.setTextColor(Ux.TXT);
        info.setTypeface(android.graphics.Typeface.MONOSPACE);
        info.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY + 1));
        info.setLineSpacing(Ux.dp(2), 1f);
        irow.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        Button refresh = new Button(this); Ux.styleButton(refresh); refresh.setText("\u27F3");
        refresh.setContentDescription(L.s("ftpInfo"));
        android.widget.LinearLayout.LayoutParams rlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(34));
        rlp.leftMargin = Ux.dp(6);
        irow.addView(refresh, rlp);
        igv.addView(irow, new LinearLayout.LayoutParams(-1, -2));
        TextView hint = new TextView(this);
        hint.setText(L.s("ftpHint"));
        hint.setTextColor(Ux.TXT);
        hint.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(Ux.BODY + 1));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = Ux.dp(6);
        igv.addView(hint, hlp);
        refresh.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            info.setText(FtpServer.infoText());
        }});
        TextView igl = new TextView(this); igl.setText(L.s("ftpInfo")); Ux.styleHeader(igl);
        ig.setClipChildren(false);
        android.widget.FrameLayout.LayoutParams igil = new android.widget.FrameLayout.LayoutParams(-1, -2);
        igil.topMargin = Ux.dp(10);
        ig.addView(igv, igil);
        android.widget.FrameLayout.LayoutParams igll = new android.widget.FrameLayout.LayoutParams(-2, -2);
        igll.leftMargin = Ux.dp(10);
        igll.topMargin = Ux.dp(10) - Ux.dp(1) - (int) (Ux.BODY * 0.5f * Ux.tscale());
        ig.addView(igl, igll);
        addGroup(body, ig);

        Ux.themeTree(body);
        box.addView(body, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.HORIZONTAL);
        tb.setBackground(Ux.navySunkenBar());
        tb.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tb.setPadding(Ux.dp(6), Ux.dp(1), Ux.dp(1), Ux.dp(1));
        TextView tico = new TextView(this); tico.setText("\uD83D\uDCE1\uFE0F"); tico.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(18)); tico.setTextColor(0xFF000000);
        tico.setGravity(android.view.Gravity.CENTER);
        tb.addView(tico, new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView ttl = new TextView(this); ttl.setText(L.s("ftpMode")); ttl.setTextColor(0xFFFFFFFF);
        ttl.getPaint().setFakeBoldText(true); ttl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ux.ts(14));
        android.widget.LinearLayout.LayoutParams ttlp = new android.widget.LinearLayout.LayoutParams(0, -2, 1f);
        ttlp.leftMargin = Ux.dp(6);
        tb.addView(ttl, ttlp);
        Button x = new Button(this); x.setText("\u2715"); Ux.styleButton(x);
        x.setPadding(0, 0, Ux.dp(5), Ux.dp(5));
        x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dlg.dismiss(); }});
        android.widget.LinearLayout.LayoutParams xlp = new android.widget.LinearLayout.LayoutParams(Ux.dp(38), Ux.dp(38));
        xlp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tb.addView(x, xlp);
        box.addView(tb, 0, new LinearLayout.LayoutParams(-1, -2));
        dlg.setContentView(box);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.getDecorView().setPadding(0, 0, 0, 0);
            w.setBackgroundDrawable(Ux.frame98());
            int wp0 = Math.min(Ux.dp(420), getResources().getDisplayMetrics().widthPixels - Ux.dp(24));
            body.measure(android.view.View.MeasureSpec.makeMeasureSpec(wp0, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
            int maxH0 = (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
            w.setLayout(wp0, Math.min(maxH0, body.getMeasuredHeight() + Ux.dp(64)));
        }
        showOwned(dlg);
    }

    /** ACTION_OPEN_DOCUMENT_TREE result → real filesystem path on the primary volume ("primary:DCIM/Camera" → /sdcard/DCIM/Camera) */
    static String treePath(android.net.Uri uri) {
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(uri);
            int c = id.indexOf(':');
            String vol = c > 0 ? id.substring(0, c) : "primary";
            String sub = (c >= 0 && id.length() > c + 1) ? id.substring(c + 1) : "";
            if (!"primary".equals(vol)) return null;   // only the primary volume is watchable
            String base = android.os.Environment.getExternalStorageDirectory().getAbsolutePath();
            return sub.length() == 0 ? base : new java.io.File(base, sub).getAbsolutePath();
        } catch (Throwable t) { return null; }
    }

    static java.util.ArrayList<String> spyDirs(android.content.SharedPreferences pf) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        String s = pf.getString("spy_dirs", "");
        if (s.length() > 0) for (String p : s.split("\n")) { p = p.trim(); if (p.length() > 0) out.add(p); }
        return out;
    }

    /** Android system camera default output folder — offered as a one-tap entry in the spy dialog */
    static final String CAM_DIR = "/sdcard/DCIM/Camera";
    static final String LAB_DIR = "/sdcard/DCIM/LUMIXLab";   // LUMIX Lab app's saved-photo folder
    static final String SPY_INBOX = "/sdcard/OpenFilm6K/spy_inbox";   // manually picked spy-mode imports

    /** true when the watched list already covers the given shortcut folder (also matches /storage/emulated/0/...) */
    static boolean hasShortcutDir(java.util.List<String> dirs, String want) {
        for (String p : dirs) {
            if (p == null) continue;
            String q = p.trim();
            if (q.endsWith("/")) q = q.substring(0, q.length() - 1);
            if (q.equals(want)) return true;
            try {
                if (new java.io.File(q).getCanonicalPath().equals(new java.io.File(want).getCanonicalPath())) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    static boolean hasCamDir(java.util.List<String> dirs) { return hasShortcutDir(dirs, CAM_DIR); }
    static boolean hasLabDir(java.util.List<String> dirs) { return hasShortcutDir(dirs, LAB_DIR); }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 1004) {   // spy: manual multi-select -> inbox -> same pipeline
            if (res != android.app.Activity.RESULT_OK || data == null) return;
            java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<android.net.Uri>();
            android.content.ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    android.content.ClipData.Item item = cd.getItemAt(i);
                    if (item != null && item.getUri() != null) uris.add(item.getUri());
                }
            } else if (data.getData() != null) uris.add(data.getData());
            importSpyImages(uris);
            return;
        }
        if (req == 1005) {   // rewind: manual multi-select -> strict filename check -> rewind ingest
            if (res != android.app.Activity.RESULT_OK || data == null) return;
            java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<android.net.Uri>();
            android.content.ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    android.content.ClipData.Item item = cd.getItemAt(i);
                    if (item != null && item.getUri() != null) uris.add(item.getUri());
                }
            } else if (data.getData() != null) uris.add(data.getData());
            importRewindImages(uris);
            return;
        }
        if (req == 1003) {   // spy: the system folder picker returned — store the real path, reopen, preselect
            if (res != android.app.Activity.RESULT_OK || data == null || data.getData() == null) return;
            String p = treePath(data.getData());
            if (p == null || !new java.io.File(p).isDirectory()) return;
            android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
            java.util.ArrayList<String> l2 = spyDirs(pf);
            if (!l2.contains(p)) {
                l2.add(p);
                pf.edit().putString("spy_dirs", android.text.TextUtils.join("\n", l2)).commit();
            }
            if (spyDlg != null && spyDlg.isShowing()) {   // stay in the dialog, rebuild + preselect the new folder
                spyDlg.dismiss();
                showSpy();
                if (spyDirSpin != null && spyDirSpin.getAdapter() != null)
                    for (int i = 0; i < spyDirSpin.getAdapter().getCount(); i++)
                        if (p.equals(spyDirSpin.getAdapter().getItem(i).toString())) { spyDirSpin.setSelection(i); break; }
            }
            return;
        }
        if (res != android.app.Activity.RESULT_OK || data == null || data.getData() == null) return;
        String dir = req == 1001 ? CUSTOM_SCENES : CUSTOM_LUTS;
        String ext = req == 1001 ? ".jpg" : ".cube";
        String name = null;
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(data.getData(), null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int ci = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (ci >= 0) name = c.getString(ci);
            }
        } catch (Throwable ig) {} finally { if (c != null) c.close(); }
        if (name == null) name = "imported" + ext;
        name = name.replaceAll("[/\\\\:]", "_");
        String low1002 = name.toLowerCase(java.util.Locale.US);
        if (req == 1002 && !low1002.endsWith(".cube") && !low1002.endsWith(".zip")) {
            MainActivity.say(L.s("notCube") + name);
            return;
        }
        if (req == 1002 && low1002.endsWith(".zip")) {   // zip: extract every .cube inside, then offer the film
            String cube0 = importLutStream(data.getData(), name);
            try { if (settingsDlg != null) settingsDlg.dismiss(); } catch (Throwable ig) {}
            settingsDlg = null;
            if (cube0 != null) askCreateFilm(cube0, true);
            return;
        }
        if (req == 1001 && !name.toLowerCase(java.util.Locale.US).endsWith(".jpg")
                && !name.toLowerCase(java.util.Locale.US).endsWith(".jpeg")) {
            MainActivity.say(L.s("notJpg") + name);
            return;
        }
        new java.io.File(dir).mkdirs();
        java.io.File dst = new java.io.File(dir, name);
        try {
            java.io.InputStream in = getContentResolver().openInputStream(data.getData());
            java.io.FileOutputStream fo = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
            in.close(); fo.close();
            MainActivity.say(L.s("imported") + name);
        } catch (Throwable t) { MainActivity.say(L.s("importFail") + t); return; }
        String selName = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        if (req == 1002) {   // ask first; the settings dialog reopens (refreshed) after the answer
            try { if (settingsDlg != null) settingsDlg.dismiss(); } catch (Throwable ig) {}
            settingsDlg = null;
            askCreateFilm(name, true);
            return;
        }
        if (settingsDlg != null && settingsDlg.isShowing()) {   // stay in the dialog, rebuild + preselect the new asset
            settingsDlg.dismiss();
            showSettings();
            Spinner t2 = req == 1001 ? setSceneSpin : setLutSpin;
            if (t2 != null && t2.getAdapter() != null)
                for (int i = 0; i < t2.getAdapter().getCount(); i++)
                    if (selName.equals(t2.getAdapter().getItem(i).toString())) { t2.setSelection(i); break; }
        }
        refreshSceneSpinner(sceneTag());
        buildNodeUI();   // LUT picker picks up new custom cubes
    }

    /** spy mode manual import: copy picked images into the inbox, then render them with the spy pipeline.
     *  The inbox is added to the watched folder list so 重新导入 can replay the whole batch later. */
    private void importSpyImages(java.util.ArrayList<android.net.Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        android.content.SharedPreferences pf = getSharedPreferences("of6k", 0);
        String film = pf.getString("spy_film", null);
        if (film == null || film.length() == 0) {
            film = selFilm();
            if (film != null && film.length() > 0) pf.edit().putString("spy_film", film).commit();
        }
        if (film == null || film.length() == 0) { MainActivity.say(L.s("spyFilm") + " " + L.s("noneItem")); return; }
        java.io.File dir = new java.io.File(SPY_INBOX);
        dir.mkdirs();
        java.util.ArrayList<java.io.File> got = new java.util.ArrayList<java.io.File>();
        for (android.net.Uri u : uris) {
            String name = null;
            android.database.Cursor c = null;
            try {
                c = getContentResolver().query(u, null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int ci = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (ci >= 0) name = c.getString(ci);
                }
            } catch (Throwable ig) {} finally { if (c != null) c.close(); }
            if (name == null || name.length() == 0) name = "spy_" + System.currentTimeMillis() + ".jpg";
            name = name.replaceAll("[/\\:]", "_");
            String low = name.toLowerCase(java.util.Locale.US);
            if (!low.endsWith(".jpg") && !low.endsWith(".jpeg")) { MainActivity.say(L.s("notJpg") + name); continue; }
            java.io.File dst = new java.io.File(dir, name);
            for (int n = 1; dst.exists() && n < 1000; n++) {
                String base = name, ext = "";
                int dot = name.lastIndexOf('.');
                if (dot > 0) { ext = name.substring(dot); base = name.substring(0, dot); }
                dst = new java.io.File(dir, base + "_" + n + ext);
            }
            try {
                java.io.InputStream in = getContentResolver().openInputStream(u);
                java.io.FileOutputStream fo = new java.io.FileOutputStream(dst);
                byte[] buf = new byte[65536]; int k;
                while ((k = in.read(buf)) > 0) fo.write(buf, 0, k);
                in.close(); fo.close();
                got.add(dst);
            } catch (Throwable t) { MainActivity.say(L.s("importFail") + t); }
        }
        if (got.isEmpty()) return;
        java.util.ArrayList<String> dirs = spyDirs(pf);
        if (!dirs.contains(SPY_INBOX)) {
            dirs.add(SPY_INBOX);
            pf.edit().putString("spy_dirs", android.text.TextUtils.join("\n", dirs)).commit();
            SpyWatcher.addWatchedDir(getApplicationContext(), SPY_INBOX);
        }
        SpyWatcher.importNow(getApplicationContext(), got);
        MainActivity.say(L.s("imported") + got.size());
        if (spyDlg != null && spyDlg.isShowing()) {   // refresh the watched-folder list + preselect the inbox
            spyDlg.dismiss();
            showSpy();
            if (spyDirSpin != null && spyDirSpin.getAdapter() != null)
                for (int i = 0; i < spyDirSpin.getAdapter().getCount(); i++)
                    if (SPY_INBOX.equals(spyDirSpin.getAdapter().getItem(i).toString())) { spyDirSpin.setSelection(i); break; }
        }
    }

    /** Rewind manual import: only strict camera filenames (DCIM...C#-FILM_####.JPG) are accepted;
     *  they render through RewindSync.importLocal so the slot film/stamp/post and rewind colour
     *  alignment all apply exactly as if the camera had pulled them. */
    private void importRewindImages(java.util.ArrayList<android.net.Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        java.io.File archive = new java.io.File("/sdcard/DCIM/OpenFilm6K_Original");
        java.io.File inbox = new java.io.File(RewindSync.REWIND_INBOX);
        inbox.mkdirs();
        java.util.LinkedHashSet<java.io.File> got = new java.util.LinkedHashSet<java.io.File>();
        int bad = 0; String badName = null;
        for (android.net.Uri u : uris) {
            String name = null;
            android.database.Cursor c = null;
            try {
                c = getContentResolver().query(u, null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int ci = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (ci >= 0) name = c.getString(ci);
                }
            } catch (Throwable ig) {} finally { if (c != null) c.close(); }
            if (name == null || name.length() == 0) name = "rewind_" + System.currentTimeMillis() + ".jpg";
            name = name.replaceAll("[/\\:]", "_");
            if (RewindSync.slotForName(name) < 0) { bad++; if (badName == null) badName = name; continue; }
            java.io.File direct = new java.io.File(archive, name);
            if (direct.isFile()) { got.add(direct); continue; }   // already archived: never make a _1 copy
            java.io.File dst = new java.io.File(inbox, name);      // keep the exact camera name (slot matching)
            try {
                java.io.InputStream in = getContentResolver().openInputStream(u);
                java.io.FileOutputStream fo = new java.io.FileOutputStream(dst);
                byte[] buf = new byte[65536]; int k;
                while ((k = in.read(buf)) > 0) fo.write(buf, 0, k);
                in.close(); fo.close();
                got.add(dst);
            } catch (Throwable t) { MainActivity.say(L.s("importFail") + t); }
        }
        if (bad > 0) MainActivity.say(L.s("rewindBadName") + badName + (bad > 1 ? " (+" + (bad - 1) + ")" : ""));
        if (got.isEmpty()) return;
        RewindSync.importLocal(getApplicationContext(), new java.util.ArrayList<java.io.File>(got));
    }

    /** selected post-process categories for the editor preview (comma list, from prefs) */
    private String pvPost() { return getSharedPreferences("of6k", 0).getString("pvpost", ""); }
    /** selected post categories as a set (from prefs) */
    private java.util.HashSet<String> pvPostSel() {
        java.util.HashSet<String> s = new java.util.HashSet<String>();
        for (String c : pvPost().split(",")) if (c.trim().length() > 0) s.add(c.trim());
        return s;
    }

    private interface PostSel { void changed(java.util.LinkedHashSet<String> sel); }

    /** post-process selector, 3 per row: leak / scratch / dust are free checkboxes; veiling, soft focus
     *  and HDF form ONE mutually exclusive radio set (tapping the selected one turns it back off). */
    private android.widget.LinearLayout postSelector(java.util.HashSet<String> sel0, final PostSel cb) {
        final java.util.LinkedHashSet<String> cur = new java.util.LinkedHashSet<String>(sel0);
        final String[] FREE = { "leak", "scratch", "dust" };
        final String[] ONE = { "veiling", "softfocus", "hdf" };
        final String[] freeN = { L.s("ppLeak"), L.s("ppScratch"), L.s("ppDust") };
        final String[] oneN = { L.s("ppVeiling"), L.s("ppSoftFocus"), L.s("ppHdf") };
        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(new Ux.Etched());
        col.setPadding(Ux.dp(8), Ux.dp(14), Ux.dp(8), Ux.dp(8));
        android.widget.LinearLayout r1 = new android.widget.LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < FREE.length; i++) {
            final String cc = FREE[i];
            android.widget.CheckBox bx = new android.widget.CheckBox(this); bx.setText(freeN[i]);
            bx.setChecked(cur.contains(cc));
            bx.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    if (v) cur.add(cc); else cur.remove(cc);
                    cb.changed(cur);
                }
            });
            r1.addView(bx, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        android.widget.LinearLayout r2 = new android.widget.LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        final java.util.ArrayList<android.widget.RadioButton> rbs = new java.util.ArrayList<android.widget.RadioButton>();
        for (int i = 0; i < ONE.length; i++) {
            final String cc = ONE[i];
            final android.widget.RadioButton rb = new android.widget.RadioButton(this); rb.setText(oneN[i]);
            rb.setChecked(cur.contains(cc));
            rb.setOnClickListener(new android.view.View.OnClickListener() {
                public void onClick(android.view.View v) {
                    boolean was = cur.contains(cc);
                    for (String c2 : ONE) cur.remove(c2);
                    if (!was) cur.add(cc);
                    for (int k = 0; k < ONE.length; k++) rbs.get(k).setChecked(cur.contains(ONE[k]));
                    cb.changed(cur);
                }
            });
            rbs.add(rb);
            r2.addView(rb, new LinearLayout.LayoutParams(0, -2, 1f));   // same 3 equal columns as the checkbox row, so they line up
        }
        col.addView(r1, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(-1, -2);
        r2p.topMargin = Ux.dp(4);
        col.addView(r2, r2p);
        return col;
    }

    private void renderPreview() {
        final String film = selFilm();
        if (film == null) return;
        if (dnPreview && !memSplit) dnPreview = false;   // safety: never stage empty day/night slots for a non-split film
        if (dnPreview) {   // final-effect preview: EXIF score interpolation over the IN-MEMORY day/night slots
            final String src2 = sceneFile();
            final boolean auto = dnAuto != null && dnAuto.isChecked();
            float sc = auto ? Engine.dayNightScore(src2) : manualScore;
            if (auto) syncSliderToPhoto();   // scene switch: slider follows the new photo's score
            else dnVal.setText(String.format(Locale.US, "%.2f", manualScore));
            Engine.scoreOverride = auto ? null : Float.valueOf(manualScore);
            commitSlot();
            try {
                String dayLut = Films.s(film + ".day", "lut", Films.s(film, "lut", "lut.cube"));
                String nightLut = Films.s(film + ".night", "lut", dayLut);
                writeTmpPipeline("EDITTMP", null, dayLut, true);                 // base: split flag only
                writeTmpPipeline("EDITTMP.day", nodesDay, dayLut, false);
                writeTmpPipeline("EDITTMP.night", nodesNight, nightLut, false);
                Films.reload("EDITTMP"); Films.reload("EDITTMP.day"); Films.reload("EDITTMP.night");
            } catch (Throwable e2) { MainActivity.say("tmp pipeline " + e2); }
            final String pvFilm = "EDITTMP";
            new Thread(new Runnable() { public void run() {
                Bitmap adj2 = null, ref2 = null;
                try {
                    String out2 = "/sdcard/OpenFilm6K/edit_preview.jpg";
                    String ldu2 = Server.postSubset(pvPost(), "leak", "dust", "veiling", "softfocus", "hdf");
                    String pvDust2 = Server.postSubset(ldu2, "dust", "veiling", "softfocus", "hdf");
                    String pvLeak2 = Server.postSubset(ldu2, "leak");
                    java.io.File psSrc2 = new java.io.File(src2);
                    if (!pvDust2.isEmpty()) { java.io.File dv2 = new java.io.File("/sdcard/OpenFilm6K/_pvdv.jpg"); String rd2 = Engine.get().applyPost(src2, dv2.getAbsolutePath(), pvDust2); if (rd2 != null && new java.io.File(rd2).exists()) psSrc2 = new java.io.File(rd2); }
                    java.io.File ps2 = Server.pvStampSource(psSrc2.getAbsolutePath(), film);
                    if (!pvLeak2.isEmpty()) { java.io.File ov2 = new java.io.File("/sdcard/OpenFilm6K/_pvov.jpg"); String rr2 = Engine.get().applyPost(ps2.getAbsolutePath(), ov2.getAbsolutePath(), pvLeak2); if (rr2 != null && new java.io.File(rr2).exists()) ps2 = new java.io.File(rr2); }
                    Engine.get().process(ps2.getAbsolutePath(), pvFilm, out2);   // watermark burned BEFORE the pipeline (incl. LUT)
                    String scr2 = Server.postSubset(pvPost(), "scratch"); if (!scr2.isEmpty()) Server.postApply(new java.io.File(out2), scr2);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    adj2 = BitmapFactory.decodeFile(out2, o);
                    ref2 = BitmapFactory.decodeFile(src2, o);   // reference is always the original
                } catch (Throwable t2) { MainActivity.say("preview EX " + t2); }
                final Bitmap fAdj = adj2, fRef = ref2;
                runOnUiThread(new Runnable() { public void run() {
                    split.setImages(fRef != null ? fRef : split.getRefBitmap(), fAdj);
                }});
                Engine.scoreOverride = null;
            }}, "dnpreview").start();
            if (auto) android.widget.Toast.makeText(this, L.s("photoScore") + String.format(java.util.Locale.US, "%.2f", sc), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (film == null) return;
        final String src = sceneFile();
        final String chain = chainStr();
        final Map<String, Float> prm = allParams();
        new Thread(new Runnable() { public void run() {
            Bitmap ref = null, adj = null;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                ref = BitmapFactory.decodeFile(src, o);   // reference is always the original
                File tmpDir = new File(Films.ROOT + "/films", "EDITTMP");
                tmpDir.mkdirs();
                String lutRef = memLut != null ? memLut : Films.s(selFilm(), "lut", editKey() + ".cube");   // memory first, then stored
                java.io.File lsrc = lutRef == null ? null : Films.lutFileByName(selFilm(), lutRef);
                // no LUT for this film (or its file vanished): stage with no lut= key at all so the
                // engine renders the chain without colour grading, instead of throwing on a missing copy.
                String lutLine = lsrc == null ? "" : "lut=lut.cube\n";
                if (lsrc != null) copy(lsrc, new File(tmpDir, "lut.cube"));
                StringBuilder props = new StringBuilder(lutLine).append("chain=").append(chain).append('\n');
                for (Map.Entry<String, Float> e : prm.entrySet())
                    props.append(e.getKey()).append('=').append(e.getValue()).append('\n');
                for (Node nd2 : nodes) if (nd2.type.equals("overlay") && nd2.list.length() > 0)
                    props.append("overlay@").append(nd2.id).append(".list=").append(propEsc(nd2.list)).append('\n');
                for (Node nd2 : nodes) if (nd2.type.equals("lut") && nd2.file != null)
                    props.append("lut@").append(nd2.id).append(".file=").append(propEsc(nd2.file)).append('\n');
                FileOutputStream fo = new FileOutputStream(new File(Films.PIPE, "EDITTMP.properties"));
                fo.write(props.toString().getBytes()); fo.close();
                Films.reload("EDITTMP");
                String out = "/sdcard/OpenFilm6K/edit_preview.jpg";
                String ldu = Server.postSubset(pvPost(), "leak", "dust", "veiling", "softfocus", "hdf");
                String pvDust = Server.postSubset(ldu, "dust", "veiling", "softfocus", "hdf");   // lens imaging: apply BEFORE the print
                String pvLeak = Server.postSubset(ldu, "leak");
                java.io.File psSrc = new java.io.File(src);
                if (!pvDust.isEmpty()) { java.io.File dv = new java.io.File("/sdcard/OpenFilm6K/_pvdv.jpg"); String rd = Engine.get().applyPost(src, dv.getAbsolutePath(), pvDust); if (rd != null && new java.io.File(rd).exists()) psSrc = new java.io.File(rd); }
                java.io.File ps = Server.pvStampSource(psSrc.getAbsolutePath(), film);
                if (!pvLeak.isEmpty()) { java.io.File ov = new java.io.File("/sdcard/OpenFilm6K/_pvov.jpg"); String rr = Engine.get().applyPost(ps.getAbsolutePath(), ov.getAbsolutePath(), pvLeak); if (rr != null && new java.io.File(rr).exists()) ps = new java.io.File(rr); }
                String r = Engine.get().process(ps.getAbsolutePath(), "EDITTMP", out);   // watermark burned BEFORE the pipeline (incl. LUT)
                String scr = Server.postSubset(pvPost(), "scratch"); if (r != null && !scr.isEmpty()) Server.postApply(new File(out), scr);
                if (r != null) adj = BitmapFactory.decodeFile(out);
            } catch (Throwable t) { MainActivity.say("preview EX " + t); }
            final Bitmap fRef = ref, fAdj = adj;
            runOnUiThread(new Runnable() { public void run() {
                split.setImages(fRef, fAdj);
            }});
        }}, "editpreview").start();
    }

    private static void copy(File s, File d) throws Exception {
        FileInputStream in = new FileInputStream(s);
        FileOutputStream out = new FileOutputStream(d);
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close(); out.close();
    }
}
