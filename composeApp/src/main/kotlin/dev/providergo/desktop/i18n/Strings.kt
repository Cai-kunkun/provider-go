package dev.providergo.desktop.i18n

/**
 * All user-facing strings.
 *
 * Kept as an interface rather than a key/value map so a missing translation is a
 * compile error, not a runtime fallback. Add a field here and the compiler will
 * flag every implementation that needs updating.
 */
internal interface Strings {
    // App chrome
    val appTagline: String
    val quit: String
    val quitKeepsGatewayRunning: String
    val cancel: String
    val save: String
    val delete: String
    val close: String
    val edit: String
    val moveUp: String
    val moveDown: String
    val enabled: String
    val preferred: String
    val prefer: String
    val disabled: String

    // Navigation
    val navOverview: String
    val navProviders: String
    val navRouting: String
    val navGateway: String
    val navSettings: String
    val navFreeModels: String

    // Free models
    val freeModelsTitle: String
    val freeModelsSubtitle: String
    val freeModelsNoneTitle: String
    val freeModelsNoneBody: String
    val freeBadgeKeyless: String
    val freeBadgeReady: String
    val freeBadgeNeedsLogin: String
    val freeBadgeSignedIn: String
    val freeBadgeDisabled: String
    val freeAccountLine: String
    val freeOpenWebsite: String
    val freeSignIn: String
    val freeSignOut: String
    val freeSignOutTitle: String
    val freeSignOutBody: String
    val freeSignedIn: String
    val freeSignedOut: String
    val freePasteToken: String
    val freeOverrideToken: String
    val freeTokenTitle: String
    val freeTokenBody: String
    val freeTokenField: String
    val freeTokenHint: String
    val freeLoginTitle: String
    val freeLoginStarting: String
    val freeLoginWaiting: String
    val freeLoginReady: String
    val freeLoginDone: String
    val freeLoginStep1: String
    val freeLoginScanQr: String
    val freeLoginPhone: String
    val freeLoginPhoneHint: String
    val freeLoginSendCode: String
    val freeLoginCodeField: String
    val freeLoginSubmit: String
    val freeLoginCodeSent: String
    val freeLoginCode: String
    val freeLoginReopen: String
    /** Shown with the remaining minutes; the vendor flow expires quickly. */
    val freeLoginExpiresIn: String
    /** Localised sign-in failures; the vendor detail stays in [FreeLoginException.message]. */
    val freeLoginErrorTimeout: String
    val freeLoginErrorCancelled: String
    val freeLoginErrorConnect: String
    val freeLoginErrorHttp: String
    val freeLoginErrorUnsupported: String

    // Overview
    val overviewTitle: String
    val overviewSubtitle: String
    val statProviders: String
    val statProvidersCaption: String
    val statActive: String
    val statActiveCaption: String
    val statKeys: String
    val statKeysCaption: String
    val statMappings: String
    val statMappingsCaption: String
    val statFreeChannels: String
    val statFreeChannelsCaption: String
    val statFreeReady: String
    val statFreeReadyCaption: String
    val sectionGateway: String
    val gatewayRunningAt: String
    val gatewayPointAgents: String
    val gatewayStarting: String
    val gatewayStopping: String
    val gatewayStoppedHint: String
    val sectionEndpoint: String
    val endpointDescription: String

    // Gateway status chip
    val chipRunning: String
    val chipStarting: String
    val chipStopping: String
    val chipError: String
    val chipStopped: String

    // Providers
    val providersTitle: String
    val providersSubtitle: String
    val addProvider: String
    val noProvidersTitle: String
    val noProvidersBody: String
    val addFirstProvider: String
    val metaDefaultModel: String
    val metaApiKeys: String
    val metaHeaders: String
    val none: String
    val apiKeys: String
    val keysEnabled: String
    val deleteProviderTitle: String
    val deleteProviderBody: String
    val savedProvider: String
    val couldNotSaveProvider: String
    val deletedProvider: String
    val deleteFailed: String
    val failed: String

    // Provider editor
    val addProviderTitle: String
    val editProviderTitle: String
    val fieldName: String
    val fieldBaseUrl: String
    val fieldBaseUrlPlaceholder: String
    val fieldBaseUrlHint: String
    val fieldDefaultModel: String
    val fieldDefaultModelHint: String
    val fieldHeaders: String
    val fieldEnabled: String
    val apiKeyField: String
    val apiKeyFieldHint: String
    val nameMustNotBeBlank: String
    val baseUrlMustBeAbsolute: String

    // API keys
    val apiKeysTitle: String
    val credentialBackendSecure: String
    val credentialBackendInsecure: String
    val noKeysYet: String
    val addKey: String
    val addKeyTitle: String
    val editKeyTitle: String
    val fieldKeyLabel: String
    val fieldApiKey: String
    val fieldApiKeyKeep: String
    val fieldApiKeyHint: String
    val useAsPreferred: String
    val keyLabelMustNotBeBlank: String
    val apiKeyMustNotBeBlank: String
    val keyAdded: String
    val keyUpdated: String
    val keyDeleted: String
    val couldNotAddKey: String
    val couldNotUpdateKey: String
    val deleteKeyTitle: String
    val deleteKeyBody: String

    // Routing
    val routingTitle: String
    val routingSubtitle: String
    val failoverOrder: String
    val failoverOrderHint: String
    val noFailoverTitle: String
    val noFailoverBody: String
    val primary: String
    val fallback: String
    val modelMappings: String
    val modelMappingsHint: String
    val addMapping: String
    val noMappingsTitle: String
    val noMappingsBody: String
    val addMappingTitle: String
    val editMappingTitle: String
    val fieldAgentModel: String
    val fieldAgentModelHint: String
    val fieldUpstreamModel: String
    val fieldUpstreamModelHint: String
    val mappingSaved: String
    val mappingSourceRequired: String
    val mappingTargetRequired: String

    // Gateway page
    val gatewayTitle: String
    val gatewaySubtitle: String
    val gatewayRuntime: String
    val gatewayManagedByApp: String
    val gatewayAdopted: String
    val gatewayFailedPrefix: String
    val gatewayBaseUrl: String
    val start: String
    val stop: String
    val restart: String
    val listenAddress: String
    // Endpoints
    /** Section title listing every callable route. */
    val endpointsTitle: String
    val endpointsSubtitle: String
    val endpointHealth: String
    val endpointChatCompletions: String
    val endpointModels: String
    val endpointAnthropicMessages: String
    /** Explains that an Anthropic SDK must point its base_url here. */
    val endpointAnthropicHint: String
    val endpointCopy: String
    val endpointCopied: String
    /** Shown when the gateway is bound beyond loopback. */
    val endpointsAuthRequired: String
    val fieldHost: String
    val fieldHostHint: String
    val fieldPort: String
    val changesApplyOnRestart: String
    val gatewayStoppedToast: String
    val gatewayStartFailed: String
    val gatewayRestartFailed: String

    // Settings
    val settingsTitle: String
    val settingsSubtitle: String
    val sectionAppearance: String
    val themeLabel: String
    val themeSystem: String
    val themeLight: String
    val themeDark: String
    val currentlyDark: String
    val currentlyLight: String
    val languageLabel: String
    val languageSystem: String
    val languageEnglish: String
    val languageChinese: String
    val languageHint: String
    // Accent / seed colour
    val accentLabel: String
    val accentHint: String
    val accentDefault: String
    /** Label for a hue slider that picks the seed colour. */
    val accentHue: String
    val accentPreview: String
    val sectionRetry: String
    val retryDescription: String
    val fieldMaxKeyAttempts: String
    val fieldMaxProviderAttempts: String
    val fieldConnectTimeout: String
    val fieldRequestTimeout: String
    val sectionStartup: String
    val autoStartLabel: String
    val sectionStorage: String
    val dataDirectory: String
    val credentialBackendLine: String
    val securityProtected: String
    val securityUnprotected: String
    val keysNeverInSqlite: String

    // Common validation
    val validationRequired: String
}
