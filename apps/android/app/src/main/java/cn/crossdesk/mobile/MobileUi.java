package cn.crossdesk.mobile;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

/** 共享视觉 Token 与基础控件工厂（Apple HIG / Linear 风格）。数值单位为 dp/sp。 */
final class MobileUi {
    static final int DANGER_FILL=0xFFFF453A;
    static final int SETTINGS_CARD_RADIUS=16, SEGMENT_HEIGHT=40, SEGMENT_INSET=3;
    static final long PRESS_DURATION_MS=150L;
    static final float PRESS_SCALE=0.98f;
    final Context context;
    final boolean dark;
    final int background, surface, input, ink, secondary, mutedIcon, line, blue, red, green;
    final int primaryFill, control, selection, accentSurface, warning, warningSurface, errorSurface, successSurface;
    final int statusGreen, statusOrange, statusRed, secondaryFill;

    MobileUi(Context context) {
        this(context,resolveThemeDark(context));
    }
    MobileUi(Context context,boolean forceDark) {
        this.context=context;
        dark=forceDark;
        background=context.getColor(dark?R.color.app_background_dark:R.color.app_background_light);
        surface=dark?0xFF121215:Color.WHITE;
        input=dark?0xFF1A1A1F:0xFFF5F5F7;
        ink=dark?0xFFEDEDEF:0xFF1D1D1F;
        secondary=dark?0xFF9898A0:0xFF6E6E73;
        mutedIcon=dark?0xFF71717A:0xFFAEAEB2;
        // 浅色 6% 黑细描边，深色 7% 白细描边
        line=dark?0x12FFFFFF:0x0F000000;
        blue=dark?0xFF0A84FF:0xFF0071E3;
        statusGreen=0xFF30D158;
        statusOrange=0xFFFF9F0A;
        statusRed=0xFFFF453A;
        // 浅色正文/错误文案使用高对比度色值，状态圆点使用标准状态色
        red=dark?statusRed:0xFFD92D20;
        green=dark?statusGreen:0xFF1A8F3C;
        primaryFill=blue;
        control=dark?0x0FFFFFFF:0x0D000000;
        selection=dark?0xFF27272A:Color.WHITE;
        accentSurface=dark?0x240A84FF:0x140071E3;
        warning=dark?statusOrange:0xFFB25E00;
        // 浅色模式提高状态色底的不透明度，保证白底上的文字与图标对比度。
        warningSurface=dark?0x24FF9F0A:0x26FF9F0A;
        errorSurface=dark?0x24FF453A:0x24FF453A;
        successSurface=dark?0x2430D158:0x2430D158;
        secondaryFill=dark?0xFF1C1C20:Color.WHITE;
    }
    private static boolean resolveThemeDark(Context context) {
        TypedValue value=new TypedValue();
        return context.getTheme().resolveAttribute(R.attr.appDarkTheme,value,true)&&value.data!=0;
    }
    static void clipRounded(View view, float radiusPx) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                int w = v.getWidth(), h = v.getHeight();
                if (w > 0 && h > 0) {
                    outline.setRoundRect(0, 0, w, h, radiusPx);
                }
            }
        });
        view.setClipToOutline(true);
    }
    static PathInterpolator easeOut() { return new PathInterpolator(0.22f, 1f, 0.36f, 1f); }
    int dp(float value) { return Math.round(value*context.getResources().getDisplayMetrics().density); }
    int hairlinePx() { return Math.max(1, Math.round(0.65f * context.getResources().getDisplayMetrics().density)); }
    GradientDrawable background(int color,int radius) {
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;
    }
    GradientDrawable pillBackground(int fill,int strokeColor,int radius) {
        GradientDrawable shape=background(fill,radius);shape.setStroke(hairlinePx(),strokeColor);return shape;
    }
    Drawable fieldBackground(){
        StateListDrawable states=new StateListDrawable();
        GradientDrawable focused=background(dark?0xFF1E1E24:Color.WHITE,12);
        focused.setStroke(Math.max(dp(1.5f),2),blue);
        states.addState(new int[]{android.R.attr.state_focused},focused);
        GradientDrawable normal=background(input,12);
        normal.setStroke(hairlinePx(),dark?0x1AFFFFFF:0x14000000);
        states.addState(new int[]{},normal);
        return states;
    }
    void card(View view,int radius) { GradientDrawable shape=background(surface,radius);shape.setStroke(hairlinePx(),line);view.setBackground(shape);view.setClipToOutline(true); }
    FrameLayout shadowCard(View content,int radius) {
        card(content,radius);
        FrameLayout wrapper=new FrameLayout(context);
        wrapper.setClipChildren(false);wrapper.setClipToPadding(false);
        if(!dark)wrapper.setBackground(new CardShadow(dp(radius),dp(12),dp(4)));
        wrapper.addView(content,new FrameLayout.LayoutParams(-1,-2));
        return wrapper;
    }
    LinearLayout column() { LinearLayout v=new LinearLayout(context);v.setOrientation(LinearLayout.VERTICAL);return v; }
    LinearLayout pageColumn(int maxWidth) {
        LinearLayout v=new LinearLayout(context){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                if(maxWidth>0&&MeasureSpec.getSize(widthSpec)>dp(maxWidth))
                    widthSpec=MeasureSpec.makeMeasureSpec(dp(maxWidth),MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        v.setOrientation(LinearLayout.VERTICAL);return v;
    }
    LinearLayout row() { LinearLayout v=new LinearLayout(context);v.setGravity(Gravity.CENTER_VERTICAL);return v; }
    TextView text(String title,int size,boolean bold) {
        TextView v=new TextView(context);v.setText(title);v.setTextSize(size);v.setTextColor(ink);v.setIncludeFontPadding(false);
        if(bold)v.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));
        if(size>=20)v.setLetterSpacing(-0.015f);
        return v;
    }
    void tabular(TextView view) {
        view.setFontFeatureSettings("tnum");
    }
    /** 深色玻璃按钮：与会话内浮层一致的高对比浅色文字与描边。 */
    TextView glassButton(String title,int textColor,int fill,int stroke,Runnable click) {
        TextView v=action(title,textColor,click);
        v.setTextSize(14);
        v.setMinHeight(dp(44));
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,TypedValue.COMPLEX_UNIT_SP);
        v.setBackground(SessionControls.glassShape(MobileUi.this,fill,stroke,10));
        return v;
    }
    /**
     * 用于 WRAP_CONTENT 高度弹窗的限高滚动容器：
     * 严禁在 WRAP_CONTENT Dialog 内给 ScrollView 设 weight=1 + 0dp（会塌缩为 0），
     * 这里基于可见窗口高度动态钳制 AT_MOST 上限，同时兼容软键盘弹出。
     */
    static final class MaxHeightScrollView extends ScrollView {
        private final MobileUi ui;
        private ViewGroup sheet;
        private View footerBox;
        MaxHeightScrollView(MobileUi ui) {
            super(ui.context);
            this.ui=ui;
            ui.hideScrollbars(this);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            setVerticalFadingEdgeEnabled(false);
            setClipChildren(true);
            setClipToPadding(true);
        }
        void attachHost(ViewGroup sheet, View footerBox) {
            this.sheet=sheet;
            this.footerBox=footerBox;
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec) {
            int visibleH=getResources().getDisplayMetrics().heightPixels;
            View root=getRootView();
            if(root!=null){
                Rect frame=new Rect();
                root.getWindowVisibleDisplayFrame(frame);
                if(frame.height()>0)visibleH=frame.height();
            }
            int headerH=0,footerH=0;
            if(sheet!=null){
                int wMode=MeasureSpec.getMode(widthSpec);
                int wSize=MeasureSpec.getSize(widthSpec);
                int headerWSpec=MeasureSpec.makeMeasureSpec(wSize,
                        wMode==MeasureSpec.UNSPECIFIED?MeasureSpec.UNSPECIFIED:MeasureSpec.AT_MOST);
                int footerWSpec=MeasureSpec.makeMeasureSpec(wSize,
                        wMode==MeasureSpec.UNSPECIFIED?MeasureSpec.UNSPECIFIED:MeasureSpec.EXACTLY);
                int unspecH=MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED);
                for(int i=0;i<sheet.getChildCount();i++){
                    View child=sheet.getChildAt(i);
                    if(child==this||child.getVisibility()==GONE)continue;
                    int h;
                    if(child==footerBox){
                        child.measure(footerWSpec,unspecH);
                        h=child.getMeasuredHeight();
                        if(child.getLayoutParams() instanceof MarginLayoutParams mlp){
                            h+=mlp.topMargin+mlp.bottomMargin;
                        }
                        footerH+=h;
                    }else{
                        child.measure(headerWSpec,unspecH);
                        h=child.getMeasuredHeight();
                        if(child.getLayoutParams() instanceof MarginLayoutParams mlp){
                            h+=mlp.topMargin+mlp.bottomMargin;
                        }
                        headerH+=h;
                    }
                }
                headerH+=sheet.getPaddingTop()+sheet.getPaddingBottom();
            }
            int maxH=Math.max(ui.dp(96),visibleH-ui.dp(48)-headerH-footerH);
            super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(maxH,MeasureSpec.AT_MOST));
        }
    }

    /** 会话内深色玻璃弹窗：圆角 16dp、GLASS_SURFACE_92 底色、GLASS_HAIRLINE 描边、限高滚动与高对比浅色文字。 */
    GlassDialog glassDialog(String title) { return new GlassDialog(title); }

    final class GlassDialog {
        private final Dialog dialog=new Dialog(context);
        private final LinearLayout contentBox;
        private final LinearLayout footerBox;
        private TextView messageView;
        private TextView positiveBtn;

        private GlassDialog(String title) {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout sheet=column();
            sheet.setPadding(dp(18),dp(16),dp(18),dp(16));
            sheet.setBackground(SessionControls.glassShape(MobileUi.this,
                    SessionControls.GLASS_SURFACE_92,Color.TRANSPARENT,16));
            sheet.setForeground(SessionControls.glassShape(MobileUi.this,
                    Color.TRANSPARENT,SessionControls.GLASS_HAIRLINE,16));
            clipRounded(sheet,dp(16));
            if(title!=null&&!title.isEmpty()){
                TextView heading=text(title,17,true);
                heading.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
                heading.setMaxLines(2);
                heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
                sheet.addView(heading);
                gap(sheet,10);
            }
            contentBox=column();
            MaxHeightScrollView scroll=new MaxHeightScrollView(MobileUi.this);
            scroll.addView(contentBox,new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.WRAP_CONTENT));
            sheet.addView(scroll,new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
            footerBox=column();
            scroll.attachHost(sheet,footerBox);
            sheet.addView(footerBox,new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
            dialog.setContentView(sheet);
            Window window=dialog.getWindow();
            if(window!=null){
                window.setBackgroundDrawableResource(android.R.color.transparent);
                window.setDimAmount(0.5f);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            dialog.setOnShowListener(ignored->{
                Window w=dialog.getWindow();
                if(w==null)return;
                int screen=context.getResources().getDisplayMetrics().widthPixels;
                int maxW=context.getResources().getConfiguration().screenWidthDp>=600?dp(400):dp(340);
                w.setLayout(Math.min(maxW,Math.max(dp(240),screen-dp(48))),
                        WindowManager.LayoutParams.WRAP_CONTENT);
                w.setGravity(Gravity.CENTER);
            });
        }

        Window window() { return dialog.getWindow(); }
        View getDecorView() {
            Window w=dialog.getWindow();
            return w==null?null:w.getDecorView();
        }
        TextView positiveButton() { return positiveBtn; }
        void setPositiveEnabled(boolean enabled) {
            if(positiveBtn==null)return;
            positiveBtn.setEnabled(enabled);
            positiveBtn.setAlpha(enabled?1f:0.45f);
        }

        GlassDialog add(View view) {
            contentBox.addView(view,new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
            return this;
        }

        GlassDialog message(String value) {
            if(messageView==null){
                messageView=text(value,14,false);
                messageView.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
                messageView.setLineSpacing(dp(3),1f);
                return add(messageView);
            }
            messageView.setText(value);
            return this;
        }

        void setMessage(String value) {
            if(messageView!=null)messageView.setText(value);
            else message(value);
        }

        /** 48dp 高选项行：选中项高亮并在右侧显示 check 图标，危险项使用红色文字。 */
        GlassDialog option(String label,boolean selected,boolean destructive,Runnable click) {
            return iconOption(null,label,selected,destructive,click);
        }

        /** 带前置图标的 48dp 选项行。 */
        GlassDialog iconOption(String iconName,String label,boolean selected,boolean destructive,Runnable click) {
            LinearLayout row=row();
            row.setMinimumHeight(dp(48));
            row.setPadding(dp(10),dp(8),dp(10),dp(8));
            if(selected)row.setBackground(SessionControls.glassShape(MobileUi.this,
                    SessionControls.GLASS_ACCENT_SOFT,SessionControls.GLASS_ACCENT_STROKE,10));
            if(iconName!=null&&!iconName.isEmpty()){
                LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(dp(18),dp(18));
                ilp.rightMargin=dp(10);
                row.addView(icon(iconName,destructive?SessionControls.GLASS_RED
                        :selected?SessionControls.GLASS_ACCENT:SessionControls.GLASS_ICON_MUTED),ilp);
            }
            TextView tv=text(label,15,selected);
            tv.setTextColor(destructive?SessionControls.GLASS_RED:SessionControls.GLASS_TEXT_PRIMARY);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(tv,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f));
            if(selected){
                LinearLayout.LayoutParams checkLp=new LinearLayout.LayoutParams(dp(18),dp(18));
                checkLp.leftMargin=dp(8);
                row.addView(icon("check",SessionControls.GLASS_ACCENT),checkLp);
            }
            row.setContentDescription(label);
            row.setClickable(true);
            row.setFocusable(true);
            SessionControls.bindPressScale(row);
            row.setOnClickListener(v->{
                dismiss();
                if(click!=null)click.run();
            });
            return add(row);
        }

        /** 底部 44dp 等宽按钮行：取消为次要样式，确认默认主色、danger 时为红色。 */
        GlassDialog buttons(String negativeLabel,String positiveLabel,boolean danger,Runnable onPositive) {
            return buttonsInternal(negativeLabel,null,positiveLabel,danger,true,null,onPositive);
        }

        /** 底部 44dp 等宽按钮行，点击确认时不自动关闭，供输入校验或请求确认后手动 dismiss。 */
        GlassDialog buttonsKeepOpen(String negativeLabel,String positiveLabel,boolean danger,Runnable onPositive) {
            return buttonsInternal(negativeLabel,null,positiveLabel,danger,false,null,onPositive);
        }

        /** 底部三按钮等宽行（如 取消 / 恢复默认 / 确定）。 */
        GlassDialog buttons3(String negativeLabel,String neutralLabel,String positiveLabel,
                             boolean danger,boolean autoDismissPositive,Runnable onNeutral,Runnable onPositive) {
            return buttonsInternal(negativeLabel,neutralLabel,positiveLabel,danger,autoDismissPositive,onNeutral,onPositive);
        }

        private GlassDialog buttonsInternal(String negativeLabel,String neutralLabel,String positiveLabel,
                                            boolean danger,boolean autoDismissPositive,
                                            Runnable onNeutral,Runnable onPositive) {
            LinearLayout bar=row();
            bar.setPadding(0,dp(14),0,0);
            int count=(negativeLabel!=null?1:0)+(neutralLabel!=null?1:0)+(positiveLabel!=null?1:0);
            int added=0;
            if(negativeLabel!=null){
                TextView cancel=glassButton(negativeLabel,SessionControls.GLASS_TEXT_PRIMARY,
                        SessionControls.GLASS_CONTROL,SessionControls.GLASS_HAIRLINE,this::dismiss);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1f);
                if(++added<count)lp.rightMargin=dp(6);
                bar.addView(cancel,lp);
            }
            if(neutralLabel!=null){
                TextView neutral=glassButton(neutralLabel,SessionControls.GLASS_TEXT_PRIMARY,
                        SessionControls.GLASS_CONTROL,SessionControls.GLASS_HAIRLINE,()->{
                            if(onNeutral!=null)onNeutral.run();
                        });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1f);
                if(++added<count)lp.rightMargin=dp(6);
                bar.addView(neutral,lp);
            }
            if(positiveLabel!=null){
                TextView confirm=glassButton(positiveLabel,Color.WHITE,
                        danger?SessionControls.GLASS_RED:primaryFill,Color.TRANSPARENT,()->{
                            if(autoDismissPositive)dismiss();
                            if(onPositive!=null)onPositive.run();
                        });
                positiveBtn=confirm;
                bar.addView(confirm,new LinearLayout.LayoutParams(0,dp(44),1f));
            }
            footerBox.addView(bar);
            return this;
        }

        /** 底部自定义等宽按钮行（例如方案管理的 4 个次要操作）。 */
        GlassDialog footerRow(View... buttons) {
            LinearLayout bar=row();
            bar.setPadding(0,dp(12),0,0);
            for(int i=0;i<buttons.length;i++){
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1f);
                if(i>0)lp.leftMargin=dp(6);
                bar.addView(buttons[i],lp);
            }
            footerBox.addView(bar);
            return this;
        }

        /** 深色输入框：与弹窗玻璃表面区分开的填充与描边。 */
        EditText input(String hint,int inputType) {
            EditText field=new EditText(context);
            field.setHint(hint);
            field.setContentDescription(hint);
            field.setInputType(inputType);
            field.setSingleLine(true);
            field.setTextSize(15);
            field.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
            field.setHintTextColor(SessionControls.GLASS_TEXT_SECONDARY);
            field.setPadding(dp(12),0,dp(12),0);
            field.setBackground(SessionControls.glassShape(MobileUi.this,
                    SessionControls.GLASS_CONTROL,SessionControls.GLASS_HAIRLINE_STRONG,10));
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            return field;
        }

        /** 深色高对比复选框。 */
        CheckBox checkBox(String label,boolean checked) {
            CheckBox cb=new CheckBox(context);
            cb.setText(label);
            cb.setTextSize(13);
            cb.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
            cb.setButtonTintList(new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
                    new int[]{SessionControls.GLASS_ACCENT,SessionControls.GLASS_TEXT_SECONDARY}));
            cb.setChecked(checked);
            return cb;
        }

        GlassDialog setCancelable(boolean cancelable) {
            dialog.setCancelable(cancelable);
            return this;
        }

        GlassDialog setCanceledOnTouchOutside(boolean cancel) {
            dialog.setCanceledOnTouchOutside(cancel);
            return this;
        }

        GlassDialog setOnDismiss(Runnable action) {
            dialog.setOnDismissListener(ignored->{if(action!=null)action.run();});
            return this;
        }

        void show() {
            if(!dialog.isShowing())dialog.show();
        }
        void dismiss() {
            if(dialog.isShowing())dialog.dismiss();
        }
        boolean isShowing() { return dialog.isShowing(); }
    }
    void hideScrollbars(View view) {
        view.setVerticalScrollBarEnabled(false);
        view.setHorizontalScrollBarEnabled(false);
    }
    void styleSwitch(Switch toggle) {
        styleSwitch(toggle, dark);
    }
    void styleSwitch(Switch toggle, boolean forceDark) {
        boolean useDark = forceDark || dark;
        int fill = useDark ? SessionControls.GLASS_ACCENT : primaryFill;
        toggle.setTextColor(useDark ? SessionControls.GLASS_TEXT_PRIMARY : ink);
        toggle.setTextSize(15);
        toggle.setMinHeight(dp(48));
        toggle.setSwitchPadding(dp(12));
        toggle.setSwitchMinWidth(dp(48));
        toggle.setTrackTintList(null);
        toggle.setThumbTintList(null);
        int trackW = dp(52), trackH = dp(26), trackRadius = dp(13);
        GradientDrawable trackOn = new GradientDrawable();
        trackOn.setColor(fill);
        trackOn.setCornerRadius(trackRadius);
        trackOn.setSize(trackW, trackH);
        GradientDrawable trackOnDisabled = new GradientDrawable();
        trackOnDisabled.setColor((fill & 0x00FFFFFF) | 0x73000000);
        trackOnDisabled.setCornerRadius(trackRadius);
        trackOnDisabled.setSize(trackW, trackH);
        GradientDrawable trackOff = new GradientDrawable();
        // 深色模式用明显高于 #121215 卡片表面的中性灰槽 + 细描边，避免融进底色
        trackOff.setColor(useDark ? 0xFF3A3A42 : 0xFFD1D1D6);
        trackOff.setStroke(hairlinePx(), useDark ? 0x2BFFFFFF : 0x14000000);
        trackOff.setCornerRadius(trackRadius);
        trackOff.setSize(trackW, trackH);
        GradientDrawable trackOffDisabled = new GradientDrawable();
        trackOffDisabled.setColor(useDark ? 0xFF232329 : 0xFFE5E5EA);
        trackOffDisabled.setStroke(hairlinePx(), useDark ? 0x14FFFFFF : 0x0F000000);
        trackOffDisabled.setCornerRadius(trackRadius);
        trackOffDisabled.setSize(trackW, trackH);
        StateListDrawable track = new StateListDrawable();
        track.addState(new int[]{-android.R.attr.state_enabled, android.R.attr.state_checked}, trackOnDisabled);
        track.addState(new int[]{-android.R.attr.state_enabled}, trackOffDisabled);
        track.addState(new int[]{android.R.attr.state_checked}, trackOn);
        track.addState(new int[]{}, trackOff);
        toggle.setTrackDrawable(track);

        int thumbSize = dp(22), thumbInset = dp(2);
        GradientDrawable thumbCircle = new GradientDrawable();
        thumbCircle.setShape(GradientDrawable.OVAL);
        thumbCircle.setColor(Color.WHITE);
        thumbCircle.setStroke(hairlinePx(), useDark ? 0x1F000000 : 0x1A000000);
        thumbCircle.setSize(thumbSize, thumbSize);
        // 屏蔽 InsetDrawable 的 padding 上报，避免 Switch 把圆形滑块向外偏移抵消留白
        toggle.setThumbDrawable(new InsetDrawable(thumbCircle, thumbInset) {
            @Override public boolean getPadding(Rect padding) {
                padding.set(0, 0, 0, 0);
                return false;
            }
        });
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static void applyPressFeedback(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled() || !ValueAnimator.areAnimatorsEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(PRESS_SCALE).scaleY(PRESS_SCALE)
                        .setDuration(PRESS_DURATION_MS).setInterpolator(easeOut()).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(PRESS_DURATION_MS).setInterpolator(easeOut()).start();
            }
            return false;
        });
    }
    TextView action(String title,int color,Runnable click) {
        TextView v=text(title,16,true);v.setGravity(Gravity.CENTER);v.setTextColor(color);
        v.setMinHeight(dp(48));v.setClickable(true);v.setFocusable(true);
        v.setOnClickListener(ignored->{if(click!=null)click.run();});
        applyPressFeedback(v);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate(){@Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName("android.widget.Button");}});
        return v;
    }
    TextView primary(String title,Runnable click) {
        TextView v=action(title,Color.WHITE,click);
        v.setMaxLines(2);v.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        v.setBackground(background(primaryFill,12));
        return v;
    }
    TextView secondaryButton(String title,Runnable click) {
        TextView v=action(title,ink,click);
        v.setTextSize(14);
        v.setMinHeight(dp(44));
        v.setPadding(dp(12),0,dp(12),0);
        v.setMaxLines(2);v.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        v.setBackground(pillBackground(secondaryFill,line,12));
        return v;
    }
    View iconButton(String icon,String label,Runnable click) {
        FrameLayout box=new FrameLayout(context);
        box.setBackground(pillBackground(surface,line,12));
        Icon glyph=new Icon(context,icon,ink);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.CENTER);
        box.addView(glyph,p);
        box.setContentDescription(label);box.setClickable(true);box.setFocusable(true);
        box.setOnClickListener(v->{if(click!=null)click.run();});
        applyPressFeedback(box);
        return box;
    }
    View statusDot(int color,int sizeDp) {
        View dot=new View(context);
        GradientDrawable shape=new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        dot.setBackground(shape);
        dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return dot;
    }
    Drawable statusDotDrawable(int color,int sizeDp) {
        GradientDrawable shape=new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        int px=dp(sizeDp);
        shape.setBounds(0,0,px,px);
        return shape;
    }
    Drawable iconDrawable(String name,int color,int sizeDp) {
        int px=dp(sizeDp);
        IconDrawable drawable=new IconDrawable(name,color,px);
        drawable.setBounds(0,0,px,px);
        return drawable;
    }
    Icon icon(String name,int color) { return new Icon(context,name,color); }
    void gap(LinearLayout parent,int height){parent.addView(new View(context),new LinearLayout.LayoutParams(1,dp(height)));}
    void divider(LinearLayout parent){View divider=new View(context);divider.setBackgroundColor(line);parent.addView(divider,new LinearLayout.LayoutParams(-1,hairlinePx()));}
    LinearLayout.LayoutParams size(int width,int height){return new LinearLayout.LayoutParams(width<0?width:dp(width),height<0?height:dp(height));}
    /** 浅色模式下为一级 Bento 卡片绘制克制的弥散投影。 */
    private static final class CardShadow extends Drawable {
        private final Paint bitmapPaint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        private final float cornerRadius,blurRadius,offsetY;
        private final int inset;
        private Bitmap bitmap;
        CardShadow(float cornerRadius,float blurRadius,float offsetY) {
            this.cornerRadius=cornerRadius;this.blurRadius=blurRadius;this.offsetY=offsetY;
            inset=(int)Math.ceil(blurRadius*2+Math.abs(offsetY));
        }
        @Override protected void onBoundsChange(Rect bounds) {
            bitmap=null;
            if(bounds.isEmpty())return;
            // Render once on a bitmap canvas: shadow layers need software rendering on API 26.
            bitmap=Bitmap.createBitmap(bounds.width()+inset*2,bounds.height()+inset*2,Bitmap.Config.ARGB_8888);
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            Paint shadowPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
            shadowPaint.setColor(Color.WHITE);
            shadowPaint.setShadowLayer(blurRadius,0,offsetY,Color.argb(Math.round(255*.045f),0,0,0));
            new Canvas(bitmap).drawRoundRect(inset,inset,inset+bounds.width(),inset+bounds.height(),cornerRadius,cornerRadius,shadowPaint);
        }
        @Override public void draw(Canvas canvas) {
            if(bitmap!=null)canvas.drawBitmap(bitmap,getBounds().left-inset,getBounds().top-inset,bitmapPaint);
        }
        @Override public void setAlpha(int alpha) { bitmapPaint.setAlpha(alpha);invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { bitmapPaint.setColorFilter(filter);invalidateSelf(); }
        // Drawable still requires this abstract method, including on API 26.
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
    private static final class IconDrawable extends Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String name;
        private final int size;
        IconDrawable(String name,int color,int size){this.name=name;this.size=size;paint.setColor(color);}
        @Override public int getIntrinsicWidth(){return size;}
        @Override public int getIntrinsicHeight(){return size;}
        @Override public void draw(Canvas c){
            Rect b=getBounds();
            if(b.isEmpty())return;
            c.save();
            c.translate(b.left,b.top);
            c.scale(b.width()/24f,b.height()/24f);
            Icon.drawGlyph(c,paint,name);
            c.restore();
        }
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
        @SuppressWarnings("deprecation")
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
    @android.annotation.SuppressLint("ViewConstructor") // Programmatic icon primitive, not inflated from XML.
    static class Icon extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG); private String name;
        Icon(Context context,String name,int color){super(context);this.name=name;paint.setColor(color);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void setName(String value){if(name.equals(value))return;name=value;invalidate();}
        void setColor(int color){if(paint.getColor()!=color){paint.setColor(color);invalidate();}}
        @Override protected void onDraw(Canvas c){
            c.save();
            c.translate(getPaddingLeft(), getPaddingTop());
            c.scale((getWidth()-getPaddingLeft()-getPaddingRight())/24f,
                    (getHeight()-getPaddingTop()-getPaddingBottom())/24f);
            drawGlyph(c,paint,name);
            c.restore();
        }
        static void drawGlyph(Canvas c,Paint paint,String name){
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.75f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            switch(name){
                case "settings":
                    Path gear=new Path();
                    float[] toothAngles={-17,-10,10,17};
                    for(int tooth=0;tooth<8;tooth++){
                        for(int corner=0;corner<4;corner++){
                            double angle=Math.toRadians(tooth*45-90+toothAngles[corner]);
                            float radius=corner==0||corner==3?7.5f:10f;
                            float x=12+radius*(float)Math.cos(angle),y=12+radius*(float)Math.sin(angle);
                            if(tooth==0&&corner==0)gear.moveTo(x,y);else gear.lineTo(x,y);
                        }
                    }
                    gear.close();c.drawPath(gear,paint);c.drawCircle(12,12,3.2f,paint);break;
                case "envelope":
                    c.drawRoundRect(2,5,22,19,2,2,paint);path(c,paint,3,6,12,13,21,6);break;
                case "history":
                    c.drawArc(4,4,21,21,215,315,false,paint);path(c,paint,3,4,3,10,9,10);path(c,paint,12,7,12,13,16,15);break;
                case "back": case "chevron_left": path(c,paint,15,5,8,12,15,19);break;
                case "chevron": case "chevron_right": path(c,paint,9,5,16,12,9,19);break;
                case "chevron_up": path(c,paint,5,15,12,8,19,15);break;
                case "chevron_down": path(c,paint,5,9,12,16,19,9);break;
                case "home":path(c,paint,2,11,12,3,22,11);path(c,paint,5,9,5,21,10,21,10,14,14,14,14,21,19,21,19,9);break;
                case "drive":path(c,paint,2,14,5,5,19,5,22,14);c.drawRoundRect(2,13,22,20,2,2,paint);c.drawPoint(6,16.5f,paint);break;
                case "up":path(c,paint,5,11,12,4,19,11);path(c,paint,12,4,12,20);break;
                case "upload":
                case "download":
                    path(c,paint,3,15,3,20,21,20,21,15);path(c,paint,12,3,12,15);
                    if(name.equals("upload"))path(c,paint,6,9,12,3,18,9);else path(c,paint,6,9,12,15,18,9);
                    break;
                case "check":path(c,paint,5,12,10,17,19,7);break;
                case "document":
                    path(c,paint,5,2,14,2,20,8,20,22,5,22,5,2);path(c,paint,14,2,14,8,20,8);
                    path(c,paint,9,12,16,12);path(c,paint,9,16,14,16);break;
                case "sheet":
                    c.drawRoundRect(3,3,21,21,2,2,paint);path(c,paint,3,9,21,9);path(c,paint,3,15,21,15);path(c,paint,10,9,10,21);break;
                case "archive":
                    path(c,paint,3,7,12,2,21,7,21,17,12,22,3,17,3,7,12,12,21,7);
                    path(c,paint,12,12,12,22);path(c,paint,7.5f,4.5f,16.5f,9.5f);break;
                case "photo":
                    c.drawRoundRect(2,3,22,21,2,2,paint);c.drawCircle(8,9,2,paint);
                    path(c,paint,3,19,9,13,12,16,17,10,22,15);break;
                case "film":
                    c.drawRoundRect(2,4,22,20,3,3,paint);path(c,paint,10,9,15,12,10,15,10,9);break;
                case "audiofile":
                    path(c,paint,9,17,9,6,20,3,20,14);c.drawOval(3,15,9,20,paint);c.drawOval(14,12,20,17,paint);break;
                case "rotate":
                    c.drawRoundRect(8,5,16,19,1.5f,1.5f,paint);
                    c.drawArc(2,2,22,22,155,105,false,paint);path(c,paint,2,12,3,16,6,13);
                    c.drawArc(2,2,22,22,335,105,false,paint);path(c,paint,18,11,21,8,22,12);break;
                case "refresh":c.drawArc(4,4,20,20,35,310,false,paint);path(c,paint,20,3,20,9,14,9);break;
                case "close":path(c,paint,6,6,18,18);path(c,paint,18,6,6,18);break;
                case "plus":path(c,paint,12,5,12,19);path(c,paint,5,12,19,12);break;
                case "minus":path(c,paint,5,12,19,12);break;
                case "arrow":path(c,paint,4,12,20,12);path(c,paint,14,6,20,12,14,18);break;
                case "command":
                    for (int i=0;i<4;i++) {
                        c.drawArc(3,3,9,9,90,270,false,paint);
                        c.drawLine(9,6,9,18,paint);
                        c.rotate(90,12,12);
                    }
                    break;
                case "keyboard_hide":
                    c.drawRoundRect(2,2,22,16,2,2,paint);for(int y=6;y<=9;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,13,17,13,paint);path(c,paint,7,20,12,23,17,20);break;
                case "gamepad":
                    path(c,paint,2,16,4,7,7,5,17,5,20,7,22,16,20,19,17,18,14,15,10,15,7,18,4,19,2,16);
                    path(c,paint,6,10,10,10);path(c,paint,8,8,8,12);c.drawPoint(15,11,paint);c.drawPoint(18,9,paint);break;
                case "keyboard":
                    c.drawRoundRect(2,5,22,19,3,3,paint);for(int y=9;y<=12;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,16,17,16,paint);break;
                case "display":c.drawRoundRect(2,3,22,17,2,2,paint);path(c,paint,12,17,12,21);path(c,paint,7,21,17,21);break;
                case "desktop":
                    c.drawRoundRect(2,4,22,19,2.5f,2.5f,paint);c.drawLine(2,15,22,15,paint);c.drawLine(8,19,16,19,paint);break;
                case "multitask":
                    c.drawRoundRect(3,6,16,19,2,2,paint);path(c,paint,8,6,8,4,21,4,21,15,16,15);break;
                case "controls":
                    c.drawRoundRect(3,3,10.5f,10.5f,2,2,paint);c.drawRoundRect(13.5f,3,21,10.5f,2,2,paint);
                    c.drawRoundRect(3,13.5f,10.5f,21,2,2,paint);c.drawRoundRect(13.5f,13.5f,21,21,2,2,paint);break;
                case "exit":
                    path(c,paint,14,4,6,4,6,20,14,20);path(c,paint,10,12,21,12);path(c,paint,17,8,21,12,17,16);break;
                case "keymap":
                    c.drawCircle(12,12,8.5f,paint);path(c,paint,12,3.5f,12,7.5f);path(c,paint,12,16.5f,12,20.5f);path(c,paint,3.5f,12,7.5f,12);path(c,paint,16.5f,12,20.5f,12);c.drawCircle(12,12,2,paint);break;
                case "edit":
                    path(c,paint,4,20,8.5f,19,19.5f,8,16,4.5f,5,15.5f,4,20);path(c,paint,13.5f,7,17,10.5f);break;
                case "trash":
                    path(c,paint,4,7,20,7);path(c,paint,9,7,9,4,15,4,15,7);path(c,paint,6.5f,7,7.5f,20,16.5f,20,17.5f,7);path(c,paint,10,11,10,16);path(c,paint,14,11,14,16);break;
                case "copy":
                    c.drawRoundRect(8,8,20,21,2,2,paint);path(c,paint,16,8,16,4,4,4,4,17,8,17);break;
                case "scroll_wheel":
                    c.drawRoundRect(7,2,17,22,5,5,paint);path(c,paint,10,7,12,5,14,7);path(c,paint,10,17,12,19,14,17);c.drawLine(10,12,14,12,paint);break;
                case "monitor_eye":
                    c.drawRoundRect(2,3,22,17,2,2,paint);
                    path(c,paint,12,17,12,21);
                    path(c,paint,7,21,17,21);
                    Path eye = new Path();
                    eye.setFillType(Path.FillType.EVEN_ODD);
                    eye.moveTo(5,10);
                    eye.quadTo(12,2,19,10);
                    eye.quadTo(12,18,5,10);
                    eye.close();
                    eye.addCircle(12,10,2.3f,Path.Direction.CCW);
                    eye.addCircle(12,10,1,Path.Direction.CW);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawPath(eye,paint);
                    break;
                case "sliders":
                    for(int y=6;y<=18;y+=6){c.drawLine(3,y,21,y,paint);c.drawCircle(y==12?15:8,y,2,paint);}break;
                case "microphone":c.drawRoundRect(9,2,15,14,3,3,paint);c.drawArc(5,4,19,18,0,180,false,paint);path(c,paint,12,18,12,22);path(c,paint,8,22,16,22);break;
                case "audio":path(c,paint,3,9,7,9,12,4,12,20,7,15,3,15,3,9);c.drawArc(10,5,21,19,-65,130,false,paint);break;
                case "audio_off":
                    path(c,paint,3,9,7,9,12,4,12,20,7,15,3,15,3,9);path(c,paint,16,9,21,15);path(c,paint,21,9,16,15);break;
                case "mouse":c.drawRoundRect(5,2,19,22,7,7,paint);path(c,paint,12,3,12,10);break;
                case "invert_wheel":
                    c.drawRoundRect(1,3,13,21,6,6,paint);path(c,paint,7,6,7,10);
                    path(c,paint,19,4,19,20);path(c,paint,16,7,19,4,22,7);path(c,paint,16,17,19,20,22,17);
                    break;
                case "cursor_follow":
                    path(c,paint, 1,2, 12,9, 6.5f,10, 10,17, 7,18.5f, 4,12, 1,16, 1,2);
                    c.drawRoundRect(14,9,23,22,4.5f,4.5f,paint);
                    path(c,paint,18.5f,11.5f,18.5f,14);
                    break;
                case "cursor_lock":
                    path(c,paint, 1,2, 13,10, 7,11, 10,17, 7,18.5f, 4,12, 1,16, 1,2);
                    c.drawRoundRect(12.5f,16,20,22,1.5f,1.5f,paint);
                    break;
                case "cursor_shackle":
                    c.drawLine(14,16,14,12.5f,paint);
                    c.drawArc(14,10.25f,18.5f,14.75f,180,180,false,paint);
                    c.drawLine(18.5f,12.5f,18.5f,16,paint);
                    break;
                case "folder":path(c,paint,2,19,2,5,9,5,12,8,22,8,22,19,2,19);break;
                case "chart":path(c,paint,3,3,3,21,22,21);path(c,paint,7,17,7,13);path(c,paint,12,17,12,8);path(c,paint,18,17,18,4);break;
                case "globe":
                    c.drawCircle(12,12,9,paint);
                    c.drawLine(3,12,21,12,paint);
                    c.drawOval(8,3,16,21,paint);
                    break;
                case "lock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,180,false,paint);c.drawPoint(12,16,paint);break;
                case "key":
                    c.drawCircle(8,8.5f,4.5f,paint);
                    path(c,paint,11.2f,11.7f,20,20.5f);
                    path(c,paint,15.5f,16f,18.5f,13f);
                    path(c,paint,18.5f,19f,21,16.5f);
                    break;
                case "unlock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,150,false,paint);c.drawPoint(12,16,paint);break;
                case "clipboard":c.drawRoundRect(4,4,20,22,2,2,paint);c.drawRoundRect(8,2,16,7,2,2,paint);break;
                case "eye":path(c,paint,2,12,6,7,12,5,18,7,22,12,18,17,12,19,6,17,2,12);c.drawCircle(12,12,3,paint);break;
                case "eye_off":
                    Path hiddenEye=new Path();
                    hiddenEye.moveTo(10,5);hiddenEye.cubicTo(15,4,19,8,22,12);
                    hiddenEye.quadTo(20.4f,14.7f,18,17);
                    hiddenEye.moveTo(6,6);hiddenEye.quadTo(3.5f,8.5f,2,12);
                    hiddenEye.cubicTo(7,20,13,21,18,17);
                    hiddenEye.moveTo(10,10);hiddenEye.cubicTo(8,13,11,16,14,14);
                    c.drawPath(hiddenEye,paint);path(c,paint,3,3,21,21);break;
                default:c.drawCircle(12,12,9,paint);path(c,paint,12,10,12,17);c.drawPoint(12,6,paint);
            }
        }
        private static void path(Canvas c,Paint paint,float... values){Path p=new Path();p.moveTo(values[0],values[1]);for(int i=2;i<values.length;i+=2)p.lineTo(values[i],values[i+1]);c.drawPath(p,paint);}
    }
}
