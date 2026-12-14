package app.kankantv.player;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

/** Indeterminate media wait. No percentage or invented download progress. */
final class WaitingIndicator extends View {
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean legacyMotion=true;
    WaitingIndicator(Context c) {
        super(c);
        brush.setColor(Color.WHITE);
        brush.setStrokeCap(Paint.Cap.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if(Build.VERSION.SDK_INT<26 && visibility==VISIBLE){
            // Read the old system setting on return to the foreground, not on every frame.
            try{
                legacyMotion=Settings.Global.getFloat(getContext().getContentResolver(),
                        Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0;
            }catch(SecurityException ignored){legacyMotion=false;}
        }
    }
    @Override protected void onDraw(Canvas canvas) {
        boolean animate=Build.VERSION.SDK_INT>=26 ? ValueAnimator.areAnimatorsEnabled() : legacyMotion;
        float r=Math.min(getWidth(),getHeight())*.5f;
        brush.setStrokeWidth(r*.22f);
        canvas.save();
        canvas.translate(getWidth()*.5f,getHeight()*.5f);
        if(animate)canvas.rotate((SystemClock.uptimeMillis()/80%10)*36f);
        for(int i=0;i<10;i++){
            brush.setAlpha(45+i*23);
            canvas.drawLine(0,-r*.54f,0,-r*.86f,brush);
            canvas.rotate(36f);
        }
        canvas.restore();
        if(animate && isShown())postInvalidateDelayed(80);
    }
}
