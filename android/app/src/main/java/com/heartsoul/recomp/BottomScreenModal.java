package com.heartsoul.recomp;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;

/**
 * The companion screen as a pop-up over the game, for a device with one
 * display. HeartSoulActivity lays it over SDL's surface in the same window
 * and opens and closes it from the controller; a touch on the dimmed game
 * around the panel closes it too.
 *
 * FIT keeps the bottom screen's design shape (300x240) at the display's full
 * height, since the view's scale steps follow the height on a wide screen;
 * touching the bars at the sides closes it. FULL covers the whole display.
 * The game keeps running under it, since the companion view needs the game
 * thread for its data and icons.
 */
final class BottomScreenModal extends FrameLayout implements BottomScreenView.PopupHost {
    private static final int DIM_COLOR = 0xB0000000;
    private static final int DESIGN_WIDTH = 300;
    private static final int DESIGN_HEIGHT = 240;

    private final BottomScreenView view;
    private boolean full;

    BottomScreenModal(Context context, boolean full) {
        super(context);
        this.full = full;
        setBackgroundColor(DIM_COLOR);
        setVisibility(GONE);
        // Key focus must stay on SDL's surface; the activity routes keys.
        setFocusable(false);
        // The whole screen, like the game under it, whatever the bars' insets.
        setFitsSystemWindows(false);
        view = new BottomScreenView(context);
        view.setFocusable(false);
        view.setPopupHost(this);
        addView(view, new FrameLayout.LayoutParams(0, 0, Gravity.CENTER));
        setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hide();
            }
        });
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int panelWidth = width;
        int panelHeight = height;
        if (!full) {
            panelWidth = height * DESIGN_WIDTH / DESIGN_HEIGHT;
            if (panelWidth > width) {
                panelWidth = width;
                panelHeight = width * DESIGN_HEIGHT / DESIGN_WIDTH;
            }
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (params.width != panelWidth || params.height != panelHeight) {
            params.width = panelWidth;
            params.height = panelHeight;
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        return insets; // no padding for the hidden bars
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // Touches outside the panel land here: never pass them to the game.
        super.onTouchEvent(event);
        return true;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    void show() {
        setVisibility(VISIBLE);
        bringToFront();
    }

    void hide() {
        setVisibility(GONE);
    }

    void toggle() {
        if (isOpen()) {
            hide();
        } else {
            show();
        }
    }

    /** A controller key while open. False when B has nothing to go back from. */
    boolean onControllerKey(int keyCode) {
        return view.onControllerKey(keyCode);
    }

    @Override
    public boolean isFullPopup() {
        return full;
    }

    /** FIT or FULL, at once (the OPTION tab). */
    @Override
    public void setFullPopup(boolean full) {
        if (this.full != full) {
            this.full = full;
            requestLayout();
        }
    }

    void setState(BottomScreenState state) {
        view.setState(state);
    }
}
