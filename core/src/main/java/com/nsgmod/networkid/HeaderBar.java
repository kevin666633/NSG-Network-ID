package com.nsgmod.networkid;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Only the space between the CGI header and the pager is a valid insertion point. */
final class HeaderBar {
    private static final String TAG = "com.nsgmod.networkid.header";

    private HeaderBar() {}

    // NSG owns both IDs. Their integer values change between builds.
    @android.annotation.SuppressLint("DiscouragedApi")
    static TextView ensure(View fragmentRoot) {
        if (fragmentRoot == null) return null;
        Context ctx = fragmentRoot.getContext();
        int cgi = ctx.getResources().getIdentifier("cgi_fragment", "id", ctx.getPackageName());
        int pager = ctx.getResources().getIdentifier("viewpager", "id", ctx.getPackageName());
        if (cgi == 0 || pager == 0) return null;

        boolean inHeader = false;
        for (View child = fragmentRoot; child.getParent() instanceof View;
             child = (View) child.getParent()) {
            if (child.getId() == cgi) inHeader = true;
            if (!inHeader || !(child.getParent() instanceof LinearLayout)) continue;
            LinearLayout parent = (LinearLayout) child.getParent();
            if (parent.getOrientation() != LinearLayout.VERTICAL) continue;
            int next = parent.indexOfChild(child) + 1;
            if (next <= 0 || next >= parent.getChildCount()) continue;
            View sibling = parent.getChildAt(next);
            boolean existing = sibling instanceof TextView && TAG.equals(sibling.getTag());
            // Some layouts have controls between the header and the pager.
            int pageIndex = existing ? next + 1 : next;
            while (pageIndex < parent.getChildCount()
                    && parent.getChildAt(pageIndex).findViewById(pager) == null) pageIndex++;
            if (pageIndex == parent.getChildCount()) continue;
            if (existing) return (TextView) sibling;

            TextView bar = create(ctx);
            float density = ctx.getResources().getDisplayMetrics().density;
            int horizontal = Math.round(6 * density);
            int vertical = Math.round(2 * density);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(horizontal, vertical, horizontal, vertical);
            parent.addView(bar, next, lp);
            return bar;
        }
        return null;
    }

    private static TextView create(Context ctx) {
        float density = ctx.getResources().getDisplayMetrics().density;
        float fontScale = ctx.getResources().getConfiguration().fontScale;
        int horizontal = Math.round(10 * density);
        int vertical = Math.round(4 * density);
        TextView bar = new TextView(ctx);
        bar.setTag(TAG);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6161B22);
        bg.setStroke(Math.max(1, Math.round(density)), 0x4058D1EB);
        bg.setCornerRadius(8f * density);
        bar.setBackground(bg);
        bar.setTextColor(0xFF58D1EB);
        bar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        bar.setPadding(horizontal, vertical, horizontal, vertical);
        bar.setMaxLines(fontScale >= 1.3f ? 3 : 2);
        bar.setEllipsize(TextUtils.TruncateAt.END);
        bar.setVisibility(View.GONE);
        return bar;
    }
}
