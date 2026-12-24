package com.desarrollodroide.pagekeeper.ui.settings

import androidx.compose.runtime.Composable

@Composable
fun PrivacyPolicyScreen(
    onBack: () -> Unit
) {
    LegalDocumentScreen(
        title = "Privacy policy",
        sections = PrivacyPolicySections,
        onBack = onBack,
    )
}

// Has to match what the app does. Anything new that is stored or sent belongs here too.
private val PrivacyPolicySections = listOf(
        LegalSection(
            heading = "In short",
            body = "Shiori is a client for a Shiori server that you choose. It has no server of its own, no ads and no analytics. What it stores stays on your phone, and what it sends goes to your server. We never receive any of it.",
        ),
        LegalSection(
            heading = "What is stored on your phone",
            body = "The address of your server, your user name, your password and your session. Your password is encrypted with a key held by Android. If Android cannot provide that key, it is stored without encryption, in the app's private storage.\n\nA copy of your library: bookmarks, tags, the articles you have opened, thumbnails and the ebooks you download.\n\nYour settings, and the technical details of the last time the app crashed. That report is not sent to anyone.",
        ),
        LegalSection(
            heading = "What is sent, and to whom",
            body = "Your user name and password go to your server when you log in, and again when the app has to renew an expired session. Your bookmarks and the changes you make to them go there too. Whoever runs that server can see them, under their own rules.\n\nIf the address of your server starts with http:// instead of https://, that traffic is not encrypted, and others on the same network could read it.",
        ),
        LegalSection(
            heading = "Other websites",
            body = "When you read an article, its pictures may come from the website it was published on. That website then sees your IP address, as it would in a browser. Links you open and things you share go to the app you choose for them.",
        ),
        LegalSection(
            heading = "App stores",
            body = "If you installed Shiori from Google Play, Google may show us crash reports and usage figures that do not identify you, depending on the settings of your phone and your Google account. Other stores have their own policies.",
        ),
        LegalSection(
            heading = "How to delete it",
            body = "Logging out removes your session, your password and your library from the phone, along with your thumbnails. If you ticked \"Fill in my details after logging out\", the server address, user name and password stay until you log in again without it.\n\nDownloaded ebooks and the last crash report stay until you clear the app's data in Android settings or uninstall it. Nothing is deleted from your server: that is done there.",
        ),
        LegalSection(
            heading = "Changes to this policy",
            body = "If the app starts to store or send anything else, this page will say so in the version that does it.",
        ),
        LegalSection(
            heading = "Contact",
            body = "For questions about this policy, write to desarrollodroide@gmail.com.",
        ),
)
