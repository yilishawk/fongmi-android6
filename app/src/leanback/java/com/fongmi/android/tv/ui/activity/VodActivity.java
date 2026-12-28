package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapter;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;
import androidx.viewpager.widget.ViewPager;
import androidx.lifecycle.ViewModelProvider;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.databinding.ActivityVodBinding;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.ui.adapter.TypeAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.CustomTitleView;
import com.fongmi.android.tv.ui.dialog.SiteDialog;
import com.fongmi.android.tv.ui.fragment.FolderFragment;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.Optional;

public class VodActivity extends BaseActivity implements TypeAdapter.OnClickListener, CustomTitleView.Listener {

    private ActivityVodBinding mBinding;
    private TypeAdapter mAdapter;
    private SiteViewModel mViewModel;
    private Site mPendingSite;
    private View mOldView;

    public static void start(Activity activity, Result result) {
        start(activity, VodConfig.get().getHome().getKey(), result);
    }

    public static void start(Activity activity, String key, Result result) {
        start(activity, key, result, null);
    }

    public static void start(Activity activity, String key, Result result, String typeId) {
        start(activity, key, result, typeId, false);
    }

    public static void start(Activity activity, String key, Result result, String typeId, boolean openFilter) {
        if (result == null || result.getTypes().isEmpty()) return;
        Intent intent = new Intent(activity, VodActivity.class);
        intent.putExtra("key", key);
        intent.putExtra("result", result);
        intent.putExtra("typeId", typeId);
        intent.putExtra("openFilter", openFilter);
        activity.startActivity(intent);
    }

    private String getKey() {
        return getIntent().getStringExtra("key");
    }

    private Result getResult() {
        return getIntent().getParcelableExtra("result");
    }

    private Class getType() {
        return mAdapter.get(mBinding.pager.getCurrentItem());
    }

    private FolderFragment getFragment() {
        return (FolderFragment) mBinding.pager.getAdapter().instantiateItem(mBinding.pager, mBinding.pager.getCurrentItem());
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityVodBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setTitle();
        setRecyclerView();
        setTypes();
        setPager();
        setInitialType();
        setViewModel();
    }

    // 左上角显示当前爬虫名：点按（遥控确认）弹出全部爬虫列表切换，
    // 左右键直接切上一个/下一个，上键刷新，与 Home 标题行为一致。
    private void setTitle() {
        Site site = VodConfig.get().getSite(getKey());
        if (TextUtils.isEmpty(site.getName())) site = VodConfig.get().getHome();
        if (!TextUtils.isEmpty(site.getName())) mBinding.title.setText(site.getName());
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(this, result -> {
            if (mPendingSite == null) return;
            Site site = mPendingSite;
            mPendingSite = null;
            Notify.dismiss();
            if (result == null || result.getTypes().isEmpty()) {
                // 新爬虫无分类/加载失败：留在当前界面，并把 home 还原回当前爬虫。
                VodConfig.get().setHome(VodConfig.get().getSite(getKey()));
                setTitle();
                Notify.show(site.getName() + " 加载失败");
                return;
            }
            // 用新爬虫的分类重开本界面（finish 旧的，返回键仍直接回 Home），
            // 避免 ViewPager 按位置复用旧爬虫的 FolderFragment。
            start(this, site.getKey(), result);
            finish();
        });
    }

    @Override
    public void showDialog() {
        SiteDialog.create().show(this);
    }

    @Override
    public void onRefresh() {
        switchSite(VodConfig.get().getSite(getKey()), true);
    }

    @Override
    public void setSite(Site item) {
        switchSite(item, false);
    }

    private void switchSite(Site item, boolean force) {
        if (item == null || item.isEmpty() || mPendingSite != null) return;
        if (!force && item.getKey().equals(getKey())) return;
        mPendingSite = item;
        VodConfig.get().setHome(item);
        mBinding.title.setText(item.getName());
        Notify.progress(this);
        mViewModel.homeContent();
    }

    @Override
    protected void initEvent() {
        mBinding.title.setListener(this);
        mBinding.pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                mBinding.recycler.setSelectedPosition(position);
                mBinding.recycler.requestFocus();
            }
        });
        mBinding.recycler.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                onChildSelected(child);
            }
        });
    }

    private void setRecyclerView() {
        mBinding.recycler.requestFocus();
        mBinding.recycler.setHorizontalSpacing(ResUtil.dp2px(16));
        mBinding.recycler.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.recycler.setAdapter(mAdapter = new TypeAdapter(this));
    }

    private void setTypes() {
        mAdapter.addAll(getResult().getTypes());
    }

    private void setPager() {
        mBinding.pager.setAdapter(new PageAdapter(getSupportFragmentManager()));
    }

    // 从合并首页按 OK 进入时落到当时停留的分类，而不是默认第一个，
    // 并直接呼出该分类的筛选（一次 OK）；无 typeId（收藏夹/切爬虫等入口）
    // 保持原行为落第一个且不开筛选。
    private void setInitialType() {
        String typeId = getIntent().getStringExtra("typeId");
        if (TextUtils.isEmpty(typeId)) return;
        int index = 0;
        for (int i = 0; i < getResult().getTypes().size(); i++) {
            if (typeId.equals(getResult().getTypes().get(i).getTypeId())) { index = i; break; }
        }
        if (index != 0) {
            mBinding.pager.setCurrentItem(index, false);
            mBinding.recycler.setSelectedPosition(index);
            mBinding.recycler.requestFocus();
        }
        if (getIntent().getBooleanExtra("openFilter", false)) {
            // 等 ViewPager 完成布局、当前页 Fragment 初始化后再开筛选，
            // 否则 toggleFilter 会因子 Fragment 未就绪被吞掉。
            int target = index;
            App.post(() -> {
                if (isFinishing() || mBinding.pager.getCurrentItem() != target) return;
                if (!isFilterVisible()) updateFilter();
            }, 150);
        }
    }

    private void onChildSelected(@Nullable RecyclerView.ViewHolder child) {
        if (mOldView != null) mOldView.setSelected(false);
        if ((mOldView = child != null ? child.itemView : null) == null) return;
        mOldView.setSelected(true);
        App.post(mRunnable, 100);
    }

    private final Runnable mRunnable = new Runnable() {
        @Override
        public void run() {
            mBinding.pager.setCurrentItem(mBinding.recycler.getSelectedPosition());
        }
    };

    private boolean isFilterVisible() {
        return Optional.ofNullable(getType()).map(Class::getFilter).orElse(false);
    }

    private void updateFilter() {
        Optional.ofNullable(getType()).ifPresent(this::updateFilter);
    }

    private void updateFilter(Class item) {
        item.setFilter(!item.getFilter());
        getFragment().toggleFilter(item.getFilter());
        mAdapter.notifyItemRangeChanged(mAdapter.indexOf(item), 1);
    }

    public void closeFilter() {
        if (isFilterVisible()) updateFilter();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (event.getType() == RefreshEvent.Type.CATEGORY) getFragment().onRefresh();
    }

    @Override
    public void onItemClick(Class item) {
        int index = mAdapter.indexOf(item);
        if (index >= 0 && index != mBinding.pager.getCurrentItem()) mBinding.pager.setCurrentItem(index, false);
        updateFilter(item);
    }

    @Override
    public void onRefresh(Class item) {
        getFragment().onRefresh();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (KeyUtil.isMenuKey(event)) updateFilter();
        if (KeyUtil.isActionDown(event) && KeyUtil.isDownKey(event) && getCurrentFocus() == mBinding.title) return mBinding.recycler.requestFocus();
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onBackInvoked() {
        if (isFilterVisible()) updateFilter();
        else if (getFragment().moveToTop()) return;
        else if (getFragment().canBack()) getFragment().goBack();
        else super.onBackInvoked();
    }

    class PageAdapter extends FragmentStatePagerAdapter {

        public PageAdapter(@NonNull FragmentManager fm) {
            super(fm);
        }

        @NonNull
        @Override
        public Fragment getItem(int position) {
            Class type = mAdapter.get(position);
            return FolderFragment.newInstance(getKey(), type);
        }

        @Override
        public int getCount() {
            return mAdapter.getItemCount();
        }

        @Override
        public void destroyItem(@NonNull ViewGroup container, int position, @NonNull Object object) {
        }
    }
}
