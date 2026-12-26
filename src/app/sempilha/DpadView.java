package app.sempilha;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** Direcional em anel com o OK no centro, como o de um controle de verdade. */
public final class DpadView extends View {

    interface Listener {
        void onKeyPressed(String key);
        void onKeyReleased();
    }

    // na ordem dos ângulos do Canvas: direita, baixo, esquerda, cima
    private static final String[] KEYS = {"CursorRight", "CursorDown", "CursorLeft", "CursorUp"};
    private static final float OK_RADIUS = 0.42f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path chevron = new Path();
    private Listener listener;
    private String pressed;

    public DpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setTypeface(Typeface typeface) {
        paint.setTypeface(typeface);
    }

    private float radius() {
        return Math.min(getWidth(), getHeight()) / 2f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = radius();
        float inner = r * OK_RADIUS;
        Context context = getContext();

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(context.getColor(R.color.tecla));
        canvas.drawCircle(cx, cy, r, paint);
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i].equals(pressed)) {
                paint.setColor(context.getColor(R.color.tecla_acesa));
                canvas.drawArc(cx - r, cy - r, cx + r, cy + r, i * 90 - 45, 90, true, paint);
            }
        }

        // setas
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(r * 0.035f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(context.getColor(R.color.texto));
        float at = r * 0.73f;
        float s = r * 0.085f;
        for (int i = 0; i < KEYS.length; i++) {
            canvas.save();
            canvas.rotate(i * 90, cx, cy);
            chevron.rewind();
            chevron.moveTo(cx + at - s / 2, cy - s);
            chevron.lineTo(cx + at + s / 2, cy);
            chevron.lineTo(cx + at - s / 2, cy + s);
            canvas.drawPath(chevron, paint);
            canvas.restore();
        }

        // OK
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(context.getColor(R.color.fundo));
        canvas.drawCircle(cx, cy, inner + r * 0.05f, paint);
        paint.setColor(context.getColor(R.color.pilha));
        canvas.drawCircle(cx, cy, "Confirm".equals(pressed) ? inner * 0.92f : inner, paint);
        paint.setColor(context.getColor(R.color.fundo));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(inner * 0.6f);
        canvas.drawText("OK", cx, cy - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private String keyAt(float x, float y) {
        float dx = x - getWidth() / 2f;
        float dy = y - getHeight() / 2f;
        double distance = Math.hypot(dx, dy);
        if (distance > radius()) return null;
        if (distance <= radius() * OK_RADIUS) return "Confirm";
        double angle = Math.toDegrees(Math.atan2(dy, dx));
        return KEYS[(int) Math.floor((angle + 405) % 360 / 90)];
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                String key = keyAt(event.getX(), event.getY());
                if (key == null) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                press(key);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return true;
        }
    }

    private void press(String key) {
        pressed = key;
        invalidate();
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (listener != null) listener.onKeyPressed(key);
    }

    private void release() {
        pressed = null;
        invalidate();
        if (listener != null) listener.onKeyReleased();
    }

    private void tap(String key) {
        press(key);
        release();
    }

    // ---------- teclado e leitor de tela ----------

    @Override
    public boolean performClick() {
        super.performClick();
        tap("Confirm");
        return true;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent event) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: tap("CursorUp"); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: tap("CursorDown"); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: tap("CursorLeft"); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: tap("CursorRight"); return true;
            default: return super.onKeyDown(code, event);
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.acao_cima, "Cima"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.acao_baixo, "Baixo"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.acao_esquerda, "Esquerda"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.acao_direita, "Direita"));
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == R.id.acao_cima) tap("CursorUp");
        else if (action == R.id.acao_baixo) tap("CursorDown");
        else if (action == R.id.acao_esquerda) tap("CursorLeft");
        else if (action == R.id.acao_direita) tap("CursorRight");
        else return super.performAccessibilityAction(action, arguments);
        return true;
    }
}
