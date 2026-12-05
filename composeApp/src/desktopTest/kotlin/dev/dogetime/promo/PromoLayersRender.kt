package dev.dogetime.promo

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.rememberHazeState
import dev.dogetime.ChofoTheme
import dev.dogetime.FloatingNavBar
import dev.dogetime.Mocha
import dev.dogetime.data.KitsuApi
import dev.dogetime.data.MediaRepository
import dev.dogetime.data.TmdbApi
import dev.dogetime.data.WatchHistoryRepository
import dev.dogetime.data.createHttpClient
import dev.dogetime.data.local.createDatabase
import dev.dogetime.domain.MediaDetails
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.WatchHistoryItem
import dev.dogetime.navigation.Destination
import dev.dogetime.ui.components.ContinueWatchingActions
import dev.dogetime.ui.components.ContinueWatchingCard
import dev.dogetime.ui.components.GlassPillButton
import dev.dogetime.ui.components.MediaCard
import dev.dogetime.ui.components.SectionHeader
import dev.dogetime.ui.components.TitleLogo
import dev.dogetime.ui.components.oneDecimal
import dev.dogetime.ui.components.sharpImageUrl
import dev.dogetime.ui.details.BackArrow
import dev.dogetime.ui.details.Backdrop
import dev.dogetime.ui.details.WatchlistControl
import dev.dogetime.ui.details.castSection
import dev.dogetime.ui.details.detailsSection
import dev.dogetime.ui.details.relatedSection
import dev.dogetime.ui.player.PlayerIcons
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

/**
 * Renders the phone Home screen, built from the app's real components and real content (today's
 * trending movies from TMDB, the hero's title logo, and the desktop app's Continue Watching), as
 * one transparent full-screen PNG per piece (hero backdrop, title, buttons, nav bar, each card...),
 * for the promo video where the screen assembles itself. Every layer comes from the same layout,
 * so they line up exactly when stacked. The artwork belongs to its owners: for personal use.
 *
 * Skipped unless CHOFO_PROMO_OUT (where the PNGs go) is set.
 */
/** The Details hero on a phone: 70% of the screen's 731dp height, as DetailsScreen sizes it. */
private val DetailsHeroHeight = 512.dp

class PromoLayersRender {

    private class PromoData(
        val hero: MediaItem,
        val heroBackdrop: String,
        val heroLogo: String?,
        val heroGenre: String?,
        val continueWatching: List<WatchHistoryItem>,
        val posters: List<MediaItem>,
        /** The hero's page, for the Details part of the video. */
        val details: MediaDetails?,
    )

    private var visible = ""
    private var emptyProgress = false
    private lateinit var data: PromoData

    @Composable
    private fun Piece(name: String, content: @Composable () -> Unit) {
        // Hidden pieces keep their place in the layout, so each layer lands where it belongs.
        Box(Modifier.graphicsLayer { alpha = if (visible == name) 1f else 0f }) { content() }
    }

    private fun WatchHistoryItem.shown() = if (emptyProgress) copy(positionMs = 0) else this

    @Composable
    private fun Home() {
        val background = MaterialTheme.colorScheme.background
        val noActions = ContinueWatchingActions({}, {}, {})
        val hero = data.hero
        Box(Modifier.fillMaxSize()) {
            Piece("bg") { Box(Modifier.fillMaxSize().background(background)) }
            // Scrolls like Home does, so the rows below the fold aren't squeezed into the screen.
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = false)) {
                // The hero, as FeaturedBanner and HeroInfo lay it out on a phone.
                Box(Modifier.fillMaxWidth().height(400.dp)) {
                    Piece("backdrop") {
                        Box(Modifier.fillMaxSize()) {
                            AsyncImage(
                                model = data.heroBackdrop,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(
                                        0f to background.copy(alpha = 0.45f),
                                        0.18f to Color.Transparent,
                                        0.5f to Color.Transparent,
                                        0.78f to background.copy(alpha = 0.75f),
                                        1f to background,
                                    ),
                                ),
                            )
                        }
                    }
                    Column(
                        Modifier.align(Alignment.BottomCenter).padding(start = 24.dp, end = 24.dp, bottom = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Piece("title") {
                            TitleLogo(
                                logoUrl = data.heroLogo, title = hero.title, showTextFallback = true,
                                maxWidth = 300.dp, maxHeight = 110.dp, textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Piece("facts") {
                            val facts = buildList {
                                add(if (hero.type == MediaType.Movie) "Movie" else "Series")
                                hero.year?.let(::add)
                                if (hero.rating > 0) add("★ ${oneDecimal(hero.rating)}")
                                data.heroGenre?.let(::add)
                            }
                            Text(
                                text = facts.joinToString("  •  "),
                                style = MaterialTheme.typography.labelLarge,
                                color = Mocha.Text.copy(alpha = 0.85f),
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Piece("more") {
                                Button(
                                    onClick = {},
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = Mocha.Text, contentColor = Mocha.Crust),
                                    contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
                                ) {
                                    Icon(PlayerIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("More info", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            Piece("watchlist") { GlassPillButton(text = "+  Watchlist", onClick = {}) }
                        }
                    }
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                        Piece("dots") {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                repeat(5) { index ->
                                    Box(
                                        Modifier.height(6.dp).width(if (index == 0) 20.dp else 6.dp).clip(CircleShape)
                                            .background(if (index == 0) Mocha.Text else Mocha.Text.copy(alpha = 0.3f)),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Piece("cwTitle") { SectionHeader("Continue Watching") }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState(), enabled = false).padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    data.continueWatching.take(2).forEachIndexed { index, item ->
                        Piece("cw${index + 1}") { ContinueWatchingCard(item.shown(), onClick = {}, actions = noActions) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Piece("trTitle") { SectionHeader("Trending Movies") }
                Row(
                    Modifier.horizontalScroll(rememberScrollState(), enabled = false).padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    data.posters.take(4).forEachIndexed { index, item ->
                        Piece("poster${index + 1}") { MediaCard(item, onClick = {}, showTitle = false) }
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) {
                Piece("nav") { FloatingNavBar(root = Destination.Home, onSelect = {}, hazeState = rememberHazeState()) }
            }
        }
    }

    /** The Details screen's backdrop, as DetailsScreen draws it on a phone (70% of the height). */
    @Composable
    private fun DetailsBackdrop() {
        val details = data.details ?: return
        Box(Modifier.fillMaxSize()) {
            Backdrop(details.item.backdropUrl ?: "", details.item.title, Modifier.fillMaxWidth().height(DetailsHeroHeight))
        }
    }

    /** Everything on the Details screen but the backdrop, on a transparent background, to cut into pieces. */
    @Composable
    private fun DetailsForeground() {
        val details = data.details ?: return
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), userScrollEnabled = false) {
            detailsSection(
                details = details,
                onWatch = { _, _ -> },
                isFavorite = false,
                onToggleFavorite = {},
                watchlist = WatchlistControl(null) {},
                drawBackdrop = false,
                heroHeight = DetailsHeroHeight,
                includeOverviewInHero = false,
            )
            castSection(details)
            relatedSection(details) {}
        }
    }

    /** The back button floating over the Details backdrop. */
    @Composable
    private fun DetailsBack() {
        IconButton(
            onClick = {},
            colors = IconButtonDefaults.iconButtonColors(containerColor = Mocha.Crust.copy(alpha = 0.5f), contentColor = Mocha.Text),
            modifier = Modifier.padding(8.dp),
        ) { Icon(BackArrow, contentDescription = "Back") }
    }

    /** Today's Home content, with every image downloaded to [dir] so each layer renders the same. */
    private fun loadData(dir: File): PromoData = runBlocking {
        val http = createHttpClient()
        val repository = MediaRepository(TmdbApi(http), KitsuApi(http))
        var count = 0
        suspend fun local(url: String?): String? {
            if (url == null) return null
            val file = File(dir, "img${count++}.${url.substringAfterLast('.', "jpg").take(4)}")
            file.writeBytes(http.get(url).readRawBytes())
            return file.absolutePath
        }
        suspend fun MediaItem.withLocalImages() = copy(posterUrl = local(posterUrl), backdropUrl = local(backdropUrl))

        val trending = repository.trending(MediaType.Movie)
        val hero = trending.first()
        val details = runCatching { repository.details(hero.type, hero.id) }.getOrNull()
        val heroLogo = local(details?.logoUrl)
        val heroBackdrop = local(hero.backdropUrl?.let { sharpImageUrl(it, 1280) })

        // The desktop app's own Continue Watching, unfinished titles first; trending shows otherwise.
        val history = runCatching {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            withTimeoutOrNull(5_000) { WatchHistoryRepository(createDatabase().watchHistoryDao(), scope).observeHistory().first() }
        }.getOrNull().orEmpty().filter { !it.isFinished }.distinctBy { it.mediaItem.id }.take(2)
        val continueWatching = history.ifEmpty {
            repository.trending(MediaType.Tv).take(2).mapIndexed { index, show ->
                WatchHistoryItem(show, 1, 3 + index, if (index == 0) 1_700_000 else 900_000, 2_700_000, 0)
            }
        }.map { it.copy(mediaItem = it.mediaItem.withLocalImages()) }

        PromoData(
            hero = hero,
            heroBackdrop = heroBackdrop ?: "",
            heroLogo = heroLogo,
            heroGenre = details?.genres?.firstOrNull(),
            continueWatching = continueWatching,
            posters = trending.drop(1).take(4).map { it.withLocalImages() },
            details = details?.copy(
                item = details.item.copy(backdropUrl = heroBackdrop, posterUrl = heroBackdrop),
                logoUrl = heroLogo,
                cast = details.cast.take(6).map { it.copy(photoUrl = local(it.photoUrl)) },
                recommendations = details.recommendations.take(4).map { it.withLocalImages() },
                similar = emptyList(),
            ),
        ).also { http.close() }
    }

    private val pieces = listOf(
        "bg", "backdrop", "title", "facts", "more", "watchlist", "dots", "cwTitle", "cw1", "cw2",
        "trTitle", "poster1", "poster2", "poster3", "poster4", "nav",
    )

    private fun renderLayer(file: File, content: @Composable () -> Unit) {
        // 1080 × 1920 at a typical phone density.
        val scene = ImageComposeScene(width = 1080, height = 1920, density = Density(2.625f)) {
            ChofoTheme {
                // The app's screens sit on a surface that sets the text colour; there's none offscreen.
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { content() }
            }
        }
        // Images load in the background: draw until they're in.
        var image = scene.render(0)
        repeat(25) { frame ->
            Thread.sleep(120)
            image = scene.render((frame + 1) * 16_000_000L)
        }
        file.writeBytes((image.encodeToData(EncodedImageFormat.PNG) ?: error("PNG encoding failed")).bytes)
        scene.close()
    }

    @Test
    fun render() {
        val out = System.getenv("CHOFO_PROMO_OUT") ?: return
        File(out).mkdirs()
        val images = File(out, "images").apply { mkdirs() }
        data = loadData(images)
        println("Promo: ${data.hero.title} | ${data.continueWatching.map { it.mediaItem.title }} | ${data.posters.map { it.title }}")
        // The Continue Watching cards a second time with empty progress bars, to fill them in.
        val layers = pieces.map { it to false } + listOf("cw1" to true, "cw2" to true)
        for ((name, empty) in layers) {
            visible = name
            emptyProgress = empty
            renderLayer(File(out, if (empty) "${name}_empty.png" else "$name.png")) { Home() }
        }
        // The Details screen: its backdrop, its back button, and the rest in one layer to cut up.
        if (data.details != null) {
            renderLayer(File(out, "d_backdrop.png")) { DetailsBackdrop() }
            renderLayer(File(out, "d_back.png")) { DetailsBack() }
            renderLayer(File(out, "d_foreground.png")) { DetailsForeground() }
        }
    }
}
