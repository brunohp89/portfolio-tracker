package io.github.brunohp89.portfolio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.brunohp89.portfolio.ui.PortfolioApp
import io.github.brunohp89.portfolio.ui.theme.PortfolioTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            // Dark by default, as agreed in the design. A theme setting comes with the settings screen.
            PortfolioTheme(darkTheme = true) {
                PortfolioApp()
            }
        }
    }
}
