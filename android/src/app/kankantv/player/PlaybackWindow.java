package app.kankantv.player;

import android.app.Dialog;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Keep one geometry for playback and its overlays, including during transient system UI. */
final class PlaybackWindow {
    private PlaybackWindow(){}

    static void prepare(Window window){
        if(window==null)return;
        if(Build.VERSION.SDK_INT>=28){
            WindowManager.LayoutParams attrs=window.getAttributes();
            attrs.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attrs);
        }
        if(Build.VERSION.SDK_INT>=30)window.setDecorFitsSystemWindows(false);
        hide(window);
    }

    @SuppressWarnings("deprecation")
    static void hide(Window window){
        if(window==null)return;
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=window.getDecorView().getWindowInsetsController();
            if(controller!=null){
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            }
        }else{
            View decor=window.getDecorView();
            int flags=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN;
            if((decor.getSystemUiVisibility()&flags)!=flags)
                decor.setSystemUiVisibility(decor.getSystemUiVisibility()|flags);
        }
    }

    static void show(Dialog dialog){
        // Match the activity before adding the dialog window so there is no visible bar frame.
        // Older AlertDialog implementations request their window features in onCreate.
        dialog.create();
        hide(dialog.getWindow());
        dialog.show();
        hide(dialog.getWindow());
    }

    static void protectCutout(View view){
        if(Build.VERSION.SDK_INT>=28)Cutout.apply(view);
    }

    @android.annotation.TargetApi(28)
    private static final class Cutout {
        static void apply(View view){
            view.setOnApplyWindowInsetsListener((v,insets)->{
                int left=0,top=0,right=0,bottom=0;
                if(Build.VERSION.SDK_INT>=30){
                    android.graphics.Insets edge=insets.getInsets(WindowInsets.Type.displayCutout());
                    left=edge.left;top=edge.top;right=edge.right;bottom=edge.bottom;
                }else{
                    DisplayCutout edge=insets.getDisplayCutout();
                    if(edge!=null){
                        left=edge.getSafeInsetLeft();top=edge.getSafeInsetTop();
                        right=edge.getSafeInsetRight();bottom=edge.getSafeInsetBottom();
                    }
                }
                if(v.getPaddingLeft()!=left||v.getPaddingTop()!=top||
                        v.getPaddingRight()!=right||v.getPaddingBottom()!=bottom)
                    v.setPadding(left,top,right,bottom);
                return insets;
            });
        }
    }
}
