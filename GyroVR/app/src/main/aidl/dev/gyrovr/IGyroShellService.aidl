package dev.gyrovr;

interface IGyroShellService {
    String ping();
    String launchApp(String packageName, int displayId);
    byte[] captureDisplay(int displayId);
    String sendKeyEvent(int displayId, int keyCode);
    void destroy();
}
