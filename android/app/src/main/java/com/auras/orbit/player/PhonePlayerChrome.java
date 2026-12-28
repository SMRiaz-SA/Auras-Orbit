package com.auras.orbit.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import com.auras.orbit.R;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

/** Presentation helpers for the landscape phone player; no playback ownership. */
final class PhonePlayerChrome {
    private PhonePlayerChrome() {}
    static int dp(Context c, float n) { return Math.round(n*c.getResources().getDisplayMetrics().density); }
    static GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(radius);
        if (border != 0) d.setStroke(1, border);
        return d;
    }

    /** Wide screens show one row; small screens give title and tools separate rows.
     *  The tool row scrolls only when all 48dp touch targets cannot fit. */
    static final class Header extends LinearLayout {
        Header(Context c) { super(c); setGravity(Gravity.CENTER_VERTICAL); }
        @Override protected void onMeasure(int w, int h) {
            if (getChildCount() == 2) {
                View identity = getChildAt(0);
                HorizontalScrollView scroll = (HorizontalScrollView)getChildAt(1);
                View tools = scroll.getChildAt(0);
                tools.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        MeasureSpec.makeMeasureSpec(dp(getContext(),48), MeasureSpec.EXACTLY));
                int available = MeasureSpec.getSize(w)-getPaddingLeft()-getPaddingRight();
                int toolWidth = tools.getMeasuredWidth();
                int identityMinimum = dp(getContext(),228);
                if (identity instanceof LinearLayout) {
                    LinearLayout row = (LinearLayout) identity;
                    int leading = row.getPaddingLeft() + row.getPaddingRight();
                    for (int i=0; i<row.getChildCount(); i++) {
                        View child = row.getChildAt(i);
                        if (child.getVisibility() == GONE) continue;
                        LayoutParams lp = (LayoutParams)child.getLayoutParams();
                        if (lp.weight > 0) continue;
                        int spec = lp.width >= 0
                                ? MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
                                : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                        child.measure(spec,MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                        leading += child.getMeasuredWidth()+lp.leftMargin+lp.rightMargin;
                    }
                    identityMinimum = Math.max(identityMinimum, leading+dp(getContext(),156));
                }
                boolean single = available >= toolWidth + identityMinimum;
                int orientation = single ? HORIZONTAL : VERTICAL;
                if (getOrientation() != orientation) setOrientation(orientation);
                LayoutParams a=(LayoutParams)identity.getLayoutParams();
                a.width=single?0:LayoutParams.MATCH_PARENT; a.weight=single?1f:0f;
                a.height=LayoutParams.WRAP_CONTENT;
                LayoutParams b=(LayoutParams)scroll.getLayoutParams();
                b.width=single?toolWidth:LayoutParams.MATCH_PARENT; b.weight=0;
                b.height=dp(getContext(),48);
            }
            super.onMeasure(w,h);
        }
    }

    // A square visual surface spans the full measured width. Only the vertical
    // insets separate the visible 34dp rectangle from the 48dp touch target.
    static Drawable actionBackground(Context c, boolean transparent) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                shape(c.getColor(R.color.orbit_button_pressed),0,0));
        states.addState(new int[]{android.R.attr.state_focused},
                shape(c.getColor(R.color.orbit_button_focus),0,0));
        states.addState(new int[]{android.R.attr.state_selected},
                shape(c.getColor(R.color.orbit_button_selected),0,0));
        states.addState(new int[]{},shape(transparent ? Color.TRANSPARENT
                : (c.getColor(R.color.orbit_panel_raised)&0x00ffffff)|0xb0000000,0,0));
        return new InsetDrawable(states,0,dp(c,7),0,dp(c,7));
    }

    static void styleAction(TextView button, boolean transparent, int horizontalPadding) {
        Context c = button.getContext();
        button.setBackgroundTintList(null);
        button.setBackground(actionBackground(c,transparent));
        // setBackground can replace padding using drawable insets. Set it LAST.
        button.setPaddingRelative(dp(c,horizontalPadding),0,dp(c,horizontalPadding),0);
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        button.setOnFocusChangeListener(null);
    }

    static void actionIcon(TextView button, String icon, int tint) {
        Icon d=new Icon(icon,tint);
        int size=dp(button.getContext(),20); d.setBounds(0,0,size,size);
        button.setCompoundDrawablesRelative(d,null,null,null);
        button.setCompoundDrawablePadding(dp(button.getContext(),4));
    }

    // The player uses the platform Material theme and draws these icons directly.
    // Programmatic-only: the transport kind determines its icon and behavior.
    @android.annotation.SuppressLint({"ViewConstructor", "AppCompatCustomView"})
    static final class TransportButton extends Button {
        private final String kind;
        private final Icon normalIcon, pauseIcon;
        TransportButton(Context c,String kind) {
            super(c); this.kind=kind;
            int color=kind.equals("play")?0xff101316:0xfff3f4f1;
            normalIcon=new Icon(kind,color);
            pauseIcon=kind.equals("play")?new Icon("pause",color):normalIcon;
            setBackgroundTintList(null);
        }
        @Override protected void onDraw(Canvas canvas) {
            int size=dp(getContext(),kind.equals("play")?32:35);
            Icon icon=kind.equals("play")&&isSelected()?pauseIcon:normalIcon;
            int x=(getWidth()-size)/2, y=(getHeight()-size)/2;
            icon.setBounds(x,y,x+size,y+size); icon.draw(canvas);
        }
    }

    static final class Icon extends Drawable {
        private final String kind; private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Icon(String kind,int tint) { this.kind=kind; p.setColor(tint); }
        private void line(Canvas c,float... points) {
            Path path=new Path(); path.moveTo(points[0],points[1]);
            for(int i=2;i<points.length;i+=2) path.lineTo(points[i],points[i+1]);
            c.drawPath(path,p);
        }
        @Override public void draw(Canvas c) {
            c.save(); Rect b=getBounds(); c.translate(b.left,b.top); c.scale(b.width()/24f,b.height()/24f);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.7f);
            p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeCap(Paint.Cap.ROUND);
            switch(kind) {
                case "sources":
                    line(c,2,7,12,2,22,7,12,12,2,7);
                    line(c,2,12,12,17,22,12); line(c,2,17,12,22,22,17); break;
                case "captions":
                    c.drawRoundRect(1.5f,4,22.5f,20,3,3,p);
                    c.drawArc(5,8,11,16,45,270,false,p); c.drawArc(13,8,19,16,45,270,false,p); break;
                case "tracks":
                    for(int i=0;i<5;i++){float x=4+i*4; float h=new float[]{5,12,20,12,5}[i];line(c,x,12-h/2,x,12+h/2);} break;
                case "fit": case "fill": case "zoom":
                    c.drawRoundRect(2,5,22,19,1,1,p);
                    if (kind.equals("fit")) { line(c,5,8,19,8); line(c,5,16,19,16); }
                    else if (kind.equals("fill")) { line(c,7,12,17,12);line(c,10,9,7,12,10,15);line(c,14,9,17,12,14,15); }
                    else {line(c,5,10,5,8,8,8);line(c,19,14,19,16,16,16);}
                    break;
                case "pip":
                    c.drawRoundRect(1.5f,4,22.5f,20,2,2,p);
                    p.setStyle(Paint.Style.FILL); c.drawRoundRect(12,11,23,20,1.5f,1.5f,p); break;
                case "play":
                    p.setStyle(Paint.Style.FILL); Path play=new Path();
                    play.moveTo(7,3);play.lineTo(21,12);play.lineTo(7,21);play.close();c.drawPath(play,p);break;
                case "pause":
                    p.setStyle(Paint.Style.FILL);c.drawRoundRect(5,3,10,21,1,1,p);
                    c.drawRoundRect(14,3,19,21,1,1,p);break;
                case "rewind": case "forward":
                    boolean forward=kind.equals("forward");
                    c.save(); if(!forward){c.translate(24,0);c.scale(-1,1);}
                    c.drawArc(2.5f,4.5f,21.5f,23,0,285,false,p);
                    line(c,15,1,19,5,14,8); c.restore();
                    p.setStyle(Paint.Style.FILL);p.setTypeface(Typeface.create(Typeface.DEFAULT,Typeface.BOLD));
                    p.setTextSize(9);p.setTextAlign(Paint.Align.CENTER);c.drawText("10",12,17,p);break;
                default: break;
            }
            c.restore();
        }
        @Override public void setAlpha(int a){p.setAlpha(a);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter f){p.setColorFilter(f);invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }

    /** Card and pointer follow the real seek thumb, independent of frame extraction. */
    static final class SeekPreview extends LinearLayout {
        final FrameLayout card;
        final ImageView frame;
        final TextView time;
        private final View pointer;
        private SeekBar bar;
        SeekPreview(Context c) {
            super(c); setOrientation(VERTICAL);setGravity(Gravity.START);setClipChildren(false);
            card=new FrameLayout(c);
            card.setBackground(shape(c.getColor(R.color.orbit_panel_raised),0,0));card.setClipToOutline(true);
            GradientDrawable border = shape(Color.TRANSPARENT,0,0);
            border.setStroke(dp(c,1),0xffa5b2ba);card.setForeground(border);
            frame=new ImageView(c);frame.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.setContentDescription("Video frame at seek target");frame.setVisibility(GONE);
            card.addView(frame,new FrameLayout.LayoutParams(-1,-1));
            time=new TextView(c);time.setText(R.string.player_initial_seek_time);time.setTextColor(Color.WHITE);
            time.setTextSize(12);time.setGravity(Gravity.CENTER);
            time.setContentDescription("Seek target time");
            time.setBackground(shape(0xd0050709,0,0));
            time.setPadding(dp(c,8),0,dp(c,8),0);
            FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(-2,dp(c,22),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            tp.bottomMargin=dp(c,3);card.addView(time,tp);
            addView(card,new LayoutParams(dp(c,160),dp(c,90)));
            pointer=new View(c){
                final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
                final Path p=new Path();
                @Override protected void onDraw(Canvas canvas) {
                    p.rewind();p.moveTo(0,0);p.lineTo(getWidth(),0);
                    p.lineTo(getWidth()/2f,getHeight());p.close();
                    paint.setColor(0xff1a2025);paint.setStyle(Paint.Style.FILL);canvas.drawPath(p,paint);
                    paint.setColor(0xffa5b2ba);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);canvas.drawPath(p,paint);
                }
            };
            addView(pointer,new LayoutParams(dp(c,12),dp(c,7)));
            setFrameAvailable(false);
            addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->position());
        }
        void bind(SeekBar seek){bar=seek;seek.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->position());}
        void setFrameAvailable(boolean available) {
            frame.setVisibility(available?VISIBLE:GONE);
            int height=dp(getContext(),available?90:28);
            if(card.getLayoutParams().height!=height){
                card.getLayoutParams().height=height;card.requestLayout();
            }
        }
        void position(){
            if(bar==null||getWidth()==0||bar.getWidth()==0)return;
            int[] a=new int[2],b=new int[2];getLocationOnScreen(a);bar.getLocationOnScreen(b);
            float fraction=bar.getProgress()/(float)Math.max(1,bar.getMax());
            if(bar.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL)fraction=1-fraction;
            float x=b[0]-a[0]+bar.getPaddingLeft()+
                    fraction*(bar.getWidth()-bar.getPaddingLeft()-bar.getPaddingRight());
            float width=card.getWidth()>0?card.getWidth():dp(getContext(),160);
            float left=Math.max(0,Math.min(getWidth()-width,x-width/2));
            card.setTranslationX(left);
            pointer.setTranslationX(Math.max(left,Math.min(left+width-pointer.getWidth(),x-pointer.getWidth()/2f)));
        }
    }
}
