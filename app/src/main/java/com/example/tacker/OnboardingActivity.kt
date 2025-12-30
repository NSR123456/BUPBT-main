package com.example.tacker

import android.content.Intent
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.viewpager2.widget.ViewPager2
import com.example.tacker.databinding.ActivityOnboardingBinding

data class OnboardingSlide(
    val title: String,
    val body: String,
    @DrawableRes val iconRes: Int
)

class OnboardingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnboardingBinding
    private lateinit var adapter: OnboardingAdapter
    private val slides by lazy {
        listOf(
            OnboardingSlide(
                title = getString(R.string.onboarding_slide_offline_title),
                body = getString(R.string.onboarding_slide_offline_body),
                iconRes = R.drawable.ic_onboarding_offline
            ),
            OnboardingSlide(
                title = getString(R.string.onboarding_slide_tracking_title),
                body = getString(R.string.onboarding_slide_tracking_body),
                iconRes = R.drawable.ic_onboarding_tracking
            ),
            OnboardingSlide(
                title = getString(R.string.onboarding_slide_permission_title),
                body = getString(R.string.onboarding_slide_permission_body),
                iconRes = R.drawable.ic_onboarding_permission
            )
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = OnboardingAdapter(slides)
        binding.onboardingPager.adapter = adapter
        binding.pageIndicator.text = indicatorText(0)

        binding.onboardingPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                binding.pageIndicator.text = indicatorText(position)
                binding.nextButton.text =
                    if (position == slides.lastIndex) getString(R.string.onboarding_finish) else getString(R.string.onboarding_continue)
            }
        })

        binding.skipButton.setOnClickListener { finishOnboarding() }
        binding.nextButton.setOnClickListener {
            val idx = binding.onboardingPager.currentItem
            if (idx == slides.lastIndex) {
                finishOnboarding()
            } else {
                binding.onboardingPager.currentItem = idx + 1
            }
        }
    }

    private fun indicatorText(position: Int): String =
        "${position + 1} of ${slides.size}"

    private fun finishOnboarding() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        prefs.edit().putBoolean(PREF_ONBOARDING_DONE, true).apply()
        startActivity(Intent(this, RoleSelectActivity::class.java))
        finish()
    }

    companion object {
        const val PREF_ONBOARDING_DONE = "pref_onboarding_done"
    }
}
