package com.fongmi.android.tv.ui.dialog;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.DialogSiteBinding;
import com.fongmi.android.tv.impl.SiteListener;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.adapter.SiteAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.crawler.SpiderDebug;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

// 打开顺序照 webhtv-android6（用户实测调过）：无 preload/缓存，每次现建；
// 先 inflate 带背景、定宽定高的空壳并 show（adapter 为 null，列表区为空），
// 第一帧画完（preDraw->post）才建 adapter 填前 48 行，下一帧展开全部。
// 数据是订阅配置里现成的内存列表（VodConfig.get().getSites()），不请求不解析。
// 前三轮（固定高度、透明壳先行、preload 预建）慢的共同原因：首帧的窗口创建、
// measure/layout/bind/合成全压在点击那一帧，框和列表一起迟到；preload 只预建
// 未挂载的视图，省的不是瓶颈，且缓存经常不命中。照 webhtv 把框和列表拆到
// 两帧，点下去立刻看到框。
// 保留本分支的列表/网格模式（webhtv 固定 3 列网格）：列数/宽度在 show 前按
// 可见站点数与模式算定，壳尺寸不变。计时日志同 webhtv（SpiderDebug, tag
// site_dialog），仍慢时导出调试日志即可定量看慢在哪一段。
public class SiteDialog extends BaseAlertDialog implements SiteAdapter.OnClickListener {

    private static final int GRID_COUNT = 10;
    private static final String TAG = "site_dialog";
    private static final int INITIAL_BATCH = 48;

    // 跨次打开复用 ViewHolder，避免每次重新 inflate 可见行（首帧 ~3s 的主因）。
    private static final RecyclerView.RecycledViewPool POOL = new RecyclerView.RecycledViewPool();

    private RecyclerView.ItemDecoration decoration;
    private DialogSiteBinding binding;
    private FragmentActivity activity;
    private Dialog directDialog;
    // 直弹模式标记：本实例从未挂到 FragmentManager，dismiss 绝不能走
    // super.dismiss()（未挂载 Fragment 会抛 not associated with a fragment
    // manager）。共享 ViewHolder 池复用时，旧 holder 的点击可能落到上一次
    // 已关闭的 SiteDialog 实例上（directDialog 已置空），更要靠此标记兜底。
    private boolean directShown;
    private SiteListener listener;
    private SiteAdapter adapter;
    private long showStart;
    private boolean action;
    private boolean listLoaded;
    private int visibleCount;
    private int type;

    public static SiteDialog create() {
        return new SiteDialog();
    }

    public SiteDialog search() {
        type = 1;
        return this;
    }

    public SiteDialog action() {
        action = true;
        return this;
    }

    public void show(FragmentActivity activity) {
        showStart = System.currentTimeMillis();
        this.activity = activity;
        if (activity instanceof SiteListener) listener = (SiteListener) activity;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        log("click received action=%s type=%s", action, type);
        showDirect(activity);
    }

    // 兼容旧调用点。
    public void showNow(FragmentActivity activity) {
        show(activity);
    }

    private boolean list() {
        return Setting.getSiteMode() == 0 || visibleCount < GRID_COUNT;
    }

    private int getCount() {
        if (list()) return 1;
        int count = (int) Math.ceil((double) visibleCount / GRID_COUNT);
        return Math.max(2, Math.min(3, count));
    }

    private int getIcon() {
        return list() ? com.fongmi.android.tv.R.drawable.ic_site_grid : com.fongmi.android.tv.R.drawable.ic_site_list;
    }

    private float getWidth() {
        return 0.4f + (getCount() - 1) * 0.2f;
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSiteBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Dialog dialog = new Dialog(requireActivity());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(getBinding().getRoot());
        initView();
        initEvent();
        return dialog;
    }

    private void showDirect(FragmentActivity activity) {
        long start = System.currentTimeMillis();
        log("inflate start");
        binding = DialogSiteBinding.inflate(activity.getLayoutInflater());
        log("inflate end cost=%sms", cost(start));
        long dialogStart = System.currentTimeMillis();
        directShown = true;
        directDialog = new Dialog(activity);
        directDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        directDialog.setContentView(binding.getRoot());
        log("dialog content ready cost=%sms total=%sms", cost(dialogStart), cost());
        long initStart = System.currentTimeMillis();
        initShellView();
        initEvent();
        log("shell init end cost=%sms total=%sms", cost(initStart), cost());
        directDialog.setOnDismissListener(d -> {
            directDialog = null;
            binding = null;
            adapter = null;
            this.activity = null;
        });
        runAfterFirstPreDraw("shell preDraw", () -> loadList(false));
        // 窗口尺寸/背景/动画在 show 前定死（webhtv 在 show 后 apply；提前定死
        // 避免首帧 resize，顺序其余与 webhtv 一致）。
        applyWindow(directDialog.getWindow());
        long showDialogStart = System.currentTimeMillis();
        log("show call start total=%sms", cost());
        directDialog.show();
        log("show call end cost=%sms total=%sms", cost(showDialogStart), cost());
    }

    @Override
    protected void initView() {
        initShellView();
        loadList(true);
    }

    private void initShellView() {
        long start = System.currentTimeMillis();
        visibleCount = 0;
        for (Site site : VodConfig.get().getSites()) if (!site.isHide() && (action || !site.isUserHidden())) visibleCount++;
        setRootWidth();
        binding.action.setVisibility(action ? View.VISIBLE : View.GONE);
        setActionEnabled(false);
        binding.recycler.setRecycledViewPool(POOL);
        binding.recycler.setAdapter(null);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        log("shell configured cost=%sms total=%sms items=%s", cost(start), cost(), visibleCount);
    }

    private void loadList(boolean immediate) {
        if (binding == null || listLoaded) return;
        listLoaded = true;
        long start = System.currentTimeMillis();
        adapter = new SiteAdapter(this, action);
        adapter.setDisplayLimit(INITIAL_BATCH);
        log("adapter created cost=%sms items=%s action=%s immediate=%s", cost(start), adapter.getTotalCount(), action, immediate);
        if (adapter.getTotalCount() == 0) {
            log("dismiss empty total=%sms", cost());
            dismiss();
            return;
        }
        long layoutStart = System.currentTimeMillis();
        // type 在挂 adapter 前设好，避免打开时 notifyDataSetChanged 全量重 bind。
        if (type != 0) adapter.setType(type);
        setType(type);
        setRecyclerView();
        setMode();
        log("view configured cost=%sms total=%sms", cost(layoutStart), cost());
        // 焦点/滚动定位放到列表首帧之后（webhtv 无 focusHome；首帧前 scroll
        // 会让首帧 traversal 多做一轮定位布局）。
        runAfterFirstPreDraw("list preDraw", () -> {
            log("fill stats %s", adapter == null ? "-" : adapter.getFillStats());
            focusHome();
            if (adapter != null) adapter.showAll();
            log("list expanded total=%sms items=%s", cost(), adapter == null ? -1 : adapter.getItemCount());
        });
    }

    private void focusHome() {
        int home = homeVisibleIndex();
        if (home > 0 && binding.recycler.getLayoutManager() instanceof GridLayoutManager) {
            ((GridLayoutManager) binding.recycler.getLayoutManager()).scrollToPositionWithOffset(home, 0);
        }
        binding.recycler.post(() -> {
            if (binding == null) return;
            RecyclerView.ViewHolder holder = binding.recycler.findViewHolderForAdapterPosition(Math.max(home, 0));
            if (holder != null) holder.itemView.requestFocus();
            else binding.recycler.requestFocus();
            log("focus home=%s total=%sms", home, cost());
        });
    }

    private int homeVisibleIndex() {
        if (adapter == null) return 0;
        Site home = VodConfig.get().getHome();
        if (home == null) return 0;
        java.util.List<Site> items = adapter.getItems();
        for (int i = 0; i < items.size(); i++) if (home.getKey().equals(items.get(i).getKey())) return i;
        return 0;
    }

    @Override
    protected void initEvent() {
        binding.mode.setOnClickListener(this::onMode);
        binding.select.setOnClickListener(v -> {
            if (adapter != null) adapter.selectAll();
        });
        binding.cancel.setOnClickListener(v -> {
            if (adapter != null) adapter.cancelAll();
        });
        binding.search.setOnClickListener(v -> setType(v.isSelected() ? 0 : 1));
        binding.change.setOnClickListener(v -> setType(v.isSelected() ? 0 : 2));
        binding.hide.setOnClickListener(v -> setType(v.isSelected() ? 0 : 3));
    }

    private void setRecyclerView() {
        if (binding.recycler.getAdapter() == null) binding.recycler.setAdapter(adapter);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setItemAnimator(null);
        if (decoration != null) binding.recycler.removeItemDecoration(decoration);
        binding.recycler.addItemDecoration(decoration = new SpaceItemDecoration(getCount(), 16));
        binding.recycler.setLayoutManager(new GridLayoutManager(getDialogActivity(), getCount()));
        log("recycler ready adapter=%s layout=%s total=%sms", binding.recycler.getAdapter() != null, binding.recycler.getLayoutManager() != null, cost());
    }

    private void setRootWidth() {
        ViewGroup.LayoutParams params = binding.getRoot().getLayoutParams();
        if (params == null) params = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.width = (int) (ResUtil.getScreenWidth() * getWidth());
        binding.getRoot().setLayoutParams(params);
    }

    private void setType(int type) {
        binding.search.setSelected(type == 1);
        binding.change.setSelected(type == 2);
        binding.hide.setSelected(type == 3);
        binding.select.setClickable(type > 0);
        binding.cancel.setClickable(type > 0);
        this.type = type;
        // adapter 未挂载时不 notify（loadList 已在挂载前设好 type）。
        if (adapter != null && binding.recycler.getAdapter() != null) adapter.setType(type);
        setActionEnabled(listLoaded && adapter != null);
    }

    private void setMode() {
        if (adapter == null) return;
        if (adapter.getTotalCount() < GRID_COUNT) Setting.putSiteMode(0);
        binding.mode.setEnabled(adapter.getTotalCount() >= GRID_COUNT);
        binding.mode.setImageResource(getIcon());
    }

    private void setWidth() {
        setWidth(getWidth());
    }

    private void onMode(View view) {
        Setting.putSiteMode(Math.abs(Setting.getSiteMode() - 1));
        if (adapter != null) adapter.refreshSiteMode();
        setRecyclerView();
        setRootWidth();
        setMode();
        if (directDialog != null) applyWindow(directDialog.getWindow());
        else setWidth();
    }

    private void setActionEnabled(boolean enabled) {
        binding.search.setEnabled(enabled);
        binding.change.setEnabled(enabled);
        binding.hide.setEnabled(enabled);
        binding.mode.setEnabled(enabled);
        binding.select.setEnabled(enabled && type > 0);
        binding.cancel.setEnabled(enabled && type > 0);
    }

    private FragmentActivity getDialogActivity() {
        return activity != null ? activity : requireActivity();
    }

    private void applyWindow(Window window) {
        if (window == null) return;
        window.setWindowAnimations(0);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        WindowManager.LayoutParams params = window.getAttributes();
        params.width = (int) (ResUtil.getScreenWidth() * getWidth());
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        params.dimAmount = 0.35f;
        window.setAttributes(params);
    }

    private void runAfterFirstPreDraw(String label, Runnable action) {
        View root = binding == null ? null : binding.getRoot();
        if (root == null) {
            if (action != null) action.run();
            return;
        }
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (root.getViewTreeObserver().isAlive()) root.getViewTreeObserver().removeOnPreDrawListener(this);
                log("%s total=%sms items=%s", label, cost(), adapter == null ? -1 : adapter.getItemCount());
                if (action != null) root.post(action);
                return true;
            }
        });
    }

    private long cost() {
        return cost(showStart);
    }

    private long cost(long start) {
        return System.currentTimeMillis() - start;
    }

    private void log(String msg, Object... args) {
        if (!SpiderDebug.isEnabled()) return;
        SpiderDebug.log(TAG, msg, args);
    }

    @Override
    public void onItemClick(Site item) {
        // 先关弹窗再通知切换：setSite 会触发 RefreshEvent/homeContent 重载，
        // 不能让它和 dismiss 互相竞态。
        SiteListener target = listener;
        dismiss();
        if (target != null) target.setSite(item);
    }

    @Override
    public void dismiss() {
        if (directDialog != null) directDialog.dismiss();
        else if (!directShown) super.dismiss();
        // 直弹模式且弹窗已关闭：无事可做，绝不走 Fragment 路径。
    }

    @Override
    public void onStart() {
        super.onStart();
        applyWindow(getDialog() == null ? null : getDialog().getWindow());
        if (adapter != null && adapter.getTotalCount() == 0) dismiss();
    }
}
