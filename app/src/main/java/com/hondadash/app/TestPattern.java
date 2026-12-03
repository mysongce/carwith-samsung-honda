package com.hondadash.app;

import android.graphics.*;
import java.util.Locale;

public final class TestPattern {
    public static final int WIDTH=848,HEIGHT=480,FPS=20;
    private static final int[] COLORS={0xffeaeaea,0xffffff00,0xff00ffff,0xff00dd33,0xffff00ff,0xffff3030,0xff3030ff};
    public static void draw(Canvas canvas,Paint paint,int frame) { draw(canvas,paint,frame,20); }

    /**
     * 校准图：外框 + 中心**正圆** + 十等分刻度。
     *
     * 用法：投到仪表后拍一张，圆若变成椭圆，就说明仪表把画布拉伸了；
     * 长短轴之比 = 拉伸倍数，按它调整回包画布比例即可消除变形。
     */
    public static void drawCalibration(Canvas canvas, Paint paint) {
        int w = canvas.getWidth(), h = canvas.getHeight();
        canvas.drawColor(0xff101010);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        paint.setColor(0xffffffff);
        canvas.drawRect(2, 2, w - 2, h - 2, paint);
        float cx = w / 2f, cy = h / 2f;
        canvas.drawLine(cx, 0, cx, h, paint);
        canvas.drawLine(0, cy, w, cy, paint);
        // 正圆（在画布像素空间是正圆；仪表拉伸后会变椭圆）
        float radius = Math.min(w, h) * 0.40f;
        paint.setStrokeWidth(6);
        paint.setColor(0xff29d5a1);
        canvas.drawCircle(cx, cy, radius, paint);
        // 十等分刻度
        paint.setStrokeWidth(2);
        paint.setColor(0xffffffff);
        for (int i = 1; i < 10; i++) {
            float x = w * i / 10f, y = h * i / 10f;
            canvas.drawLine(x, 0, x, 14, paint);
            canvas.drawLine(x, h - 14, x, h, paint);
            canvas.drawLine(0, y, 14, y, paint);
            canvas.drawLine(w - 14, y, w, y, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextSize(Math.max(16f, w / 22f));
        paint.setColor(0xffffffff);
        canvas.drawText("CALIBRATION", 16, paint.getTextSize() + 12, paint);
        paint.setTextSize(Math.max(14f, w / 30f));
        canvas.drawText(w + "x" + h + " · circle must be round", 16, h - 18, paint);
    }
    public static void draw(Canvas canvas,Paint paint,int frame,int fps) {
        canvas.drawColor(0xff101a2b);
        for(int i=0;i<COLORS.length;i++) {
            paint.setColor(COLORS[i]);canvas.drawRect(i*WIDTH/7f,0,(i+1)*WIDTH/7f,130,paint);
        }
        paint.setColor(Color.WHITE);paint.setTypeface(Typeface.create(Typeface.MONOSPACE,Typeface.BOLD));
        paint.setTextSize(43);canvas.drawText("CARWITHIN",32,204,paint);
        paint.setTextSize(25);canvas.drawText("H.264  |  TARGET "+fps+" FPS",32,254,paint);
        paint.setTextSize(33);canvas.drawText(String.format(Locale.US,"FRAME %06d  TIME %05.2fs",frame,frame/(double)fps),32,320,paint);
        paint.setColor(0xff29d5a1);float x=32+(frame*9)%700;
        canvas.drawRoundRect(x,360,x+76,415,12,12,paint);
        paint.setColor(Color.WHITE);paint.setTextSize(20);canvas.drawText("P2P / UDP 5012 + RTCP 5013",32,458,paint);
    }
}
