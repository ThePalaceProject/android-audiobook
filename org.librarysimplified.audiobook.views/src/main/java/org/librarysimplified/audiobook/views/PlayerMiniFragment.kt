package org.librarysimplified.audiobook.views

import android.animation.Animator
import android.animation.ValueAnimator
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.reactivex.disposables.CompositeDisposable
import org.librarysimplified.audiobook.api.PlayerEvent
import org.librarysimplified.audiobook.api.PlayerEvent.PlayerEventWithPosition.PlayerEventPlaybackBuffering
import org.librarysimplified.audiobook.api.PlayerEvent.PlayerEventWithPosition.PlayerEventPlaybackPaused
import org.librarysimplified.audiobook.api.PlayerEvent.PlayerEventWithPosition.PlayerEventPlaybackPreparing
import org.librarysimplified.audiobook.api.PlayerEvent.PlayerEventWithPosition.PlayerEventPlaybackStarted
import org.librarysimplified.audiobook.api.PlayerEvent.PlayerEventWithPosition.PlayerEventPlaybackStopped
import org.librarysimplified.audiobook.api.PlayerPauseReason
import org.librarysimplified.audiobook.views.PlayerViewCommand.PlayerViewCoverImageChanged
import org.librarysimplified.audiobook.views.PlayerViewCommand.PlayerViewNavigationCloseAll
import org.librarysimplified.audiobook.views.PlayerViewCommand.PlayerViewNavigationExpand

/**
 * A compact, single-line player. It shows the cover, title, and transport controls for the
 * currently-open book. It does not manage its own visibility; the hosting activity decides
 * when to show and hide it. It emits [PlayerViewNavigationCloseAll] when its close button is
 * pressed and [PlayerViewNavigationExpand] when the bar is tapped to expand to the full player.
 */

class PlayerMiniFragment : PlayerBaseFragment() {
  private lateinit var author: TextView
  private lateinit var close: LinearLayout
  private lateinit var cover: ImageView
  private lateinit var playPause: LinearLayout
  private lateinit var playPauseIcon: ImageView
  private lateinit var skipBack: LinearLayout
  private lateinit var skipForward: LinearLayout
  private lateinit var textContainer: LinearLayout
  private lateinit var title: TextView

  private var subscriptions: CompositeDisposable = CompositeDisposable()
  private val animators: MutableList<ValueAnimator> = ArrayList()
  private var scrollingEnabled = false
  private var lastContainerWidth = 0

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?
  ): View? {
    val layout =
      inflater.inflate(R.layout.player_mini_view, container, false)

    this.author = layout.findViewById(R.id.player_mini_author)
    this.close = layout.findViewById(R.id.player_mini_close)
    this.cover = layout.findViewById(R.id.player_mini_cover)
    this.playPause = layout.findViewById(R.id.player_mini_play_pause)
    this.playPauseIcon = layout.findViewById(R.id.player_mini_play_pause_icon)
    this.skipBack = layout.findViewById(R.id.player_mini_skip_back)
    this.skipForward = layout.findViewById(R.id.player_mini_skip_forward)
    this.textContainer = layout.findViewById(R.id.player_mini_text_container)
    this.title = layout.findViewById(R.id.player_mini_title)

    this.cover.setImageBitmap(PlayerModel.coverImage?.cover)
    this.title.text = PlayerModel.bookTitle
    this.author.text = PlayerModel.bookAuthor
    this.setPlayPauseButtonAppropriately()

    // Re-measure and restart the marquees whenever the container learns its width.
    this.textContainer.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
      val newWidth = right - left
      if (this.scrollingEnabled && newWidth > 0 && newWidth != this.lastContainerWidth) {
        this.lastContainerWidth = newWidth
        this.startMarquees(newWidth)
      }
    }

    this.close.setOnClickListener {
      PlayerModel.submitViewCommand(PlayerViewNavigationCloseAll)
    }

    this.skipBack.setOnClickListener {
      PlayerModel.skipBack()
    }

    this.skipForward.setOnClickListener {
      PlayerModel.skipForward()
    }

    // Tapping the bar, anywhere except the buttons, expands to the full player.
    layout
      .findViewById<LinearLayout>(R.id.player_mini_bar)
      .setOnClickListener {
        PlayerModel.submitViewCommand(PlayerViewNavigationExpand)
      }

    return layout
  }

  override fun onStart() {
    super.onStart()

    this.subscriptions = CompositeDisposable()
    this.subscriptions.add(
      PlayerModel.playerEvents
        .subscribe(this::onPlayerEvent)
    )

    this.subscriptions.add(
      PlayerModel.viewCommands
        .subscribe(this::onPlayerViewCommand)
    )

    this.scrollingEnabled = true
    val width = this.textContainer.width
    if (width > 0) {
      this.startMarquees(width)
    }
  }

  override fun onStop() {
    this.scrollingEnabled = false
    this.cancelMarquees()
    this.title.translationX = 0f
    this.author.translationX = 0f
    this.subscriptions.dispose()
    super.onStop()
  }

  private fun startMarquees(containerWidth: Int) {
    this.cancelMarquees()

    for (textView in arrayListOf(this.title, this.author)) {
      val textWidth = textView.paint.measureText(textView.text.toString())

      // The text fits: leave it static and let the container clip the (unused) translation.
      if (textWidth <= containerWidth) {
        textView.translationX = 0f
        textView.invalidate()
        continue
      }

      // Make the view as wide as the text so its left edge is the text's left edge.
      val layoutParams = textView.layoutParams as? LinearLayout.LayoutParams ?: textView.layoutParams
      if (layoutParams is LinearLayout.LayoutParams) {
        layoutParams.width = Math.round(textWidth)
        textView.layoutParams = layoutParams
      }

      val density =
        this
          .requireContext()
          .resources.displayMetrics.density
      val speedPxPerSecond = MARQUEE_SPEED_DP_PER_SECOND * density

      // First pass: the view starts with its left edge aligned to the container's left edge,
      // scrolls left until its right edge is aligned to the container's left edge (the entire
      // view is then clipped), then the loop restarts from the right edge.
      val durationMs = (textWidth / speedPxPerSecond * 1000f).toLong()

      val firstPass = ValueAnimator.ofFloat(0f, -textWidth)
      firstPass.duration = durationMs
      firstPass.interpolator = LinearInterpolator()
      firstPass.addUpdateListener {
        textView.translationX = it.animatedValue as Float
      }
      firstPass.addListener(
        object : Animator.AnimatorListener {
          override fun onAnimationStart(animation: Animator) = Unit

          override fun onAnimationEnd(animation: Animator) {
            this@PlayerMiniFragment.onFirstPassEnded(textView, containerWidth, textWidth, speedPxPerSecond)
          }

          override fun onAnimationCancel(animation: Animator) = Unit

          override fun onAnimationRepeat(animation: Animator) = Unit
        }
      )
      firstPass.start()
      this.animators.add(firstPass)
    }
  }

  private fun onFirstPassEnded(
    textView: TextView,
    containerWidth: Int,
    textWidth: Float,
    speedPxPerSecond: Float
  ) {
    // Snap the view so its left edge is at the container's right edge, then scroll left again.
    val durationMs = ((containerWidth + textWidth) / speedPxPerSecond * 1000f).toLong()

    val loop = ValueAnimator.ofFloat(containerWidth.toFloat(), -textWidth)
    loop.duration = durationMs
    loop.interpolator = LinearInterpolator()
    loop.repeatCount = ValueAnimator.INFINITE
    loop.addUpdateListener {
      textView.translationX = it.animatedValue as Float
    }
    loop.start()
    this.animators.add(loop)
  }

  private fun cancelMarquees() {
    for (animator in this.animators) {
      animator.cancel()
    }
    this.animators.clear()
  }

  private fun onPlayerEvent(event: PlayerEvent) {
    when (event) {
      is PlayerEventPlaybackStarted,
      is PlayerEventPlaybackBuffering,
      is PlayerEventPlaybackPreparing -> {
        this.setButtonToShowPause()
      }

      is PlayerEventPlaybackPaused,
      is PlayerEventPlaybackStopped -> {
        this.setButtonToShowPlay()
      }

      else -> {
        // Nothing to do
      }
    }
  }

  private fun onPlayerViewCommand(command: PlayerViewCommand) {
    when (command) {
      is PlayerViewCoverImageChanged -> {
        this.cover.setImageBitmap(PlayerModel.coverImage?.cover)
      }

      else -> {
        // Navigation and other commands are handled by the hosting activity.
        // Nothing to do.
      }
    }
  }

  private fun setPlayPauseButtonAppropriately() {
    if (PlayerModel.isPlaying) {
      this.setButtonToShowPause()
    } else {
      this.setButtonToShowPlay()
    }
  }

  private fun setButtonToShowPlay() {
    this.playPauseIcon.setImageResource(R.drawable.play)
    this.playPause.setOnClickListener {
      PlayerModel.play()
    }
    this.playPause.contentDescription =
      this.getString(R.string.audiobook_accessibility_play)
  }

  private fun setButtonToShowPause() {
    this.playPauseIcon.setImageResource(R.drawable.round_pause_24)
    this.playPause.setOnClickListener {
      PlayerModel.pause(PlayerPauseReason.PAUSE_REASON_USER_EXPLICITLY_PAUSED)
    }
    this.playPause.contentDescription =
      this.getString(R.string.audiobook_accessibility_pause)
  }

  companion object {
    private const val MARQUEE_SPEED_DP_PER_SECOND = 30f
  }
}
