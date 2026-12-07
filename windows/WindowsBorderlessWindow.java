package mindustry.desktop;

import arc.util.Log;
import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;

import static com.sun.jna.platform.win32.WinUser.*;

final class WindowsBorderlessWindow{
    private static final int WS_EX_DLGMODALFRAME = 0x00000001, WS_EX_WINDOWEDGE = 0x00000100;
    private static final int WS_EX_CLIENTEDGE = 0x00000200, WS_EX_APPWINDOW = 0x00040000;
    private static final int frame = WS_POPUP | WS_CAPTION | WS_THICKFRAME | WS_SYSMENU |
        WS_MINIMIZEBOX | WS_MAXIMIZEBOX | WS_MAXIMIZE | WS_MINIMIZE;
    private static final int extendedFrame = WS_EX_DLGMODALFRAME | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE;
    private static final int refreshFrame = SWP_FRAMECHANGED | SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER;

    private static Windowed windowed;

    private WindowsBorderlessWindow(){}

    static boolean setFullscreen(boolean fullscreen){
        if(fullscreen == (windowed != null)) return true;
        try{
            if(fullscreen) return enter();
            if(!restore(windowed)) return false;
            windowed = null;
            return true;
        }catch(RuntimeException | LinkageError error){
            Log.err("Could not change the Windows borderless window.", error);
            return false;
        }
    }

    private static boolean enter(){
        HWND handle = findSdlWindow();
        if(handle == null) return failed("find the game window");

        User32 user32 = User32.INSTANCE;
        var placement = new WINDOWPLACEMENT();
        if(!user32.GetWindowPlacement(handle, placement).booleanValue()) return failed("read the game window position");

        var monitor = new MONITORINFO();
        if(!user32.GetMonitorInfo(user32.MonitorFromWindow(handle, MONITOR_DEFAULTTONEAREST), monitor).booleanValue()){
            return failed("find the game monitor");
        }

        var prior = new Windowed(handle, user32.GetWindowLong(handle, GWL_STYLE),
            user32.GetWindowLong(handle, GWL_EXSTYLE), placement);
        RECT bounds = monitor.rcMonitor;
        boolean applied = false;
        try{
            if(placement.showCmd == SW_SHOWMAXIMIZED) user32.ShowWindow(handle, SW_RESTORE);

            // Avoid WS_POPUP, which can give a monitor-sized OpenGL window fullscreen presentation.
            applied = setStyle(handle, GWL_STYLE, prior.style & ~frame)
                && setStyle(handle, GWL_EXSTYLE, (prior.extendedStyle & ~extendedFrame) | WS_EX_APPWINDOW)
                && user32.SetWindowPos(handle, null, bounds.left, bounds.top,
                    bounds.right - bounds.left, bounds.bottom - bounds.top, refreshFrame);
            if(!applied) return failed("size the borderless window to the monitor");

            windowed = prior;
            return true;
        }finally{
            if(!applied) restore(prior);
        }
    }

    private static boolean restore(Windowed state){
        User32 user32 = User32.INSTANCE;
        boolean style = setStyle(state.handle, GWL_STYLE, state.style & ~(WS_MAXIMIZE | WS_MINIMIZE));
        boolean extendedStyle = setStyle(state.handle, GWL_EXSTYLE, state.extendedStyle);
        boolean placement = user32.SetWindowPlacement(state.handle, state.placement).booleanValue();
        boolean refresh = user32.SetWindowPos(state.handle, null, 0, 0, 0, 0, refreshFrame | SWP_NOSIZE | SWP_NOMOVE);
        if(!style || !extendedStyle || !placement || !refresh) return failed("restore the game window");
        return true;
    }

    private static boolean setStyle(HWND handle, int index, int style){
        Native.setLastError(0);
        return User32.INSTANCE.SetWindowLong(handle, index, style) != 0 || Native.getLastError() == 0;
    }

    private static HWND findSdlWindow(){
        // SDL creates the game window on the same thread that handles the fullscreen setting.
        HWND[] window = {null};
        User32 user32 = User32.INSTANCE;
        char[] className = new char[64];
        user32.EnumThreadWindows(Kernel32.INSTANCE.GetCurrentThreadId(), (handle, ignored) -> {
            int length = user32.GetClassName(handle, className, className.length);
            if(length == 0 || !new String(className, 0, length).equals("SDL_app") || !user32.IsWindowVisible(handle)){
                return true;
            }
            window[0] = handle;
            return false;
        }, null);
        return window[0];
    }

    private static boolean failed(String operation){
        Log.warn("Could not @ (Windows error @).", operation, Native.getLastError());
        return false;
    }

    private record Windowed(HWND handle, int style, int extendedStyle, WINDOWPLACEMENT placement){}
}
