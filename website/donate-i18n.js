/**
 * Lightweight client-side localization for donate.html.
 * Supports top Freerouting user locales via ?lang=<code> or navigator.language,
 * with graceful fallback to English.
 */
(function() {
    'use strict';

    var TRANSLATIONS = {
        en: {
            tag: 'Sustainable Open Source',
            title: 'Support Freerouting Development',
            subtitle: 'Help keep Freerouting free, independent, and continuously improving for PCB designers worldwide.',
            lang_label: 'Language:',
            tab_monthly: 'Monthly Sponsorship',
            tab_onetime: 'One-Time Support',
            regional_hint_prefix: 'Paying via Alipay, TWINT, iDEAL, or BLIK?',
            regional_hint_action: 'Switch to One-Time Support',
            badge_recommended: 'Recommended',
            badge_popular: 'Most Popular',

            tier_supporter_title: 'Supporter',
            tier_supporter_desc: 'Covers cloud API hosting and keeps automated builds and test pipelines running.',
            tier_supporter_cta: 'Sponsor $5/mo',

            tier_hwpro_title: 'Hardware Pro',
            tier_hwpro_desc: 'Funds AI-assisted bug fixes, DRC accuracy checks, and weekly routing-engine improvements.',
            tier_hwpro_cta: 'Sponsor $15/mo',

            tier_patron_title: 'Project Patron',
            tier_patron_desc: 'Funds new routing features, complex PR reviews, and 1,100-board regression benchmarking.',
            tier_patron_cta: 'Sponsor $50/mo',

            tier_silver_title: 'Silver Sponsor',
            tier_silver_desc: 'Priority issue and pull request triage, direct maintainer contact, and official EU VAT invoicing.',
            tier_silver_cta: 'Sponsor $200/mo',

            tier_gold_title: 'Gold Sponsor',
            tier_gold_desc: 'Dedicated priority issue and pull request support, direct maintainer contact, and official EU VAT invoicing.',
            tier_gold_cta: 'Sponsor $500/mo',

            tier_custom_monthly_title: 'Custom Amount',
            tier_custom_monthly_desc: 'Choose your own recurring monthly sponsorship amount via GitHub Sponsors (zero processing fees).',
            tier_custom_monthly_cta: 'Sponsor',

            tier_coffee_title: 'Coffee Backer',
            tier_coffee_desc: 'Covers a day of cloud API hosting and automated CI checks.',
            tier_coffee_cta: 'Donate $10',

            tier_enthusiast_title: 'Board Enthusiast',
            tier_enthusiast_desc: 'Funds an AI-assisted bug investigation and fix.',
            tier_enthusiast_cta: 'Donate $25',

            tier_power_title: 'Power Router',
            tier_power_desc: 'Funds a routing-engine optimization pass and full benchmark run.',
            tier_power_cta: 'Donate $50',

            tier_champion_title: 'Open Source Champion',
            tier_champion_desc: 'Funds a focused feature sprint or complex DRC refactor.',
            tier_champion_cta: 'Donate $100',

            tier_benefactor_title: 'Benefactor',
            tier_benefactor_desc: 'Covers a full week of development tooling, compute, and maintenance.',
            tier_benefactor_cta: 'Donate $250',

            tier_custom_onetime_title: 'Custom Amount',
            tier_custom_onetime_desc: 'Choose any one-time amount via Stripe (cards, Apple Pay, Google Pay, Alipay, or regional methods).',
            tier_custom_onetime_cta: 'Donate',

            story_heading: 'Why your support matters',
            story_p1: 'If you have ever used Freerouting, you know how satisfying it is to watch the routing engine solve the puzzle of connecting your PCB traces, saving hours of tedious manual routing.',
            story_p2: 'Today, Freerouting powers tens of thousands of hardware engineers, makers, and students worldwide, running well over 100,000 automated routing sessions every single month.',
            story_p3: 'Keeping a project of this scale reliable takes dedicated maintenance hours, active API server hosting, and continuous validation across more than 1,100 PCB benchmarks.',
            story_p4: 'Most of the project\'s direct cash expenses go to AI coding models from multiple providers, which let a solo maintainer squash tricky geometric bugs, review pull requests, and ship improvements much faster. I continually benchmark models to stretch every dollar for maximum value back into Freerouting.',
            story_p5: 'If Freerouting has saved you time or helped bring your hardware projects to life, please consider a recurring monthly sponsorship or a one-time donation. Even a small monthly pledge makes a lasting difference.',
            story_signoff: 'Thank you for being part of this journey and keeping open-source hardware tooling independent!',
            story_role: '(Lead Developer & Maintainer)',

            channels_heading: 'Supported Payment Methods & Global Channels',
            ch_cards_title: 'Credit & Debit Cards (Global)',
            ch_cards_desc: 'Supports Visa, Mastercard, American Express, Discover, Diners Club, JCB, and UnionPay worldwide.',
            ch_wallets_title: 'Digital Wallets (1-Click Checkout)',
            ch_wallets_desc: 'Fast and secure checkout with Apple Pay, Google Pay, and Link by Stripe on any supported device.',
            ch_alipay_title: 'Alipay (China)',
            ch_alipay_desc: 'Donors in China can donate directly via Alipay on all one-time Stripe checkout tiers.',
            ch_regional_title: 'European & Regional Payment Methods',
            ch_regional_desc: 'TWINT (Switzerland), Revolut Pay, SEPA Direct Debit, iDEAL & Wero (Netherlands / EU), BLIK (Poland), Bancontact (Belgium), EPS (Austria), MobilePay (Denmark & Finland), Klarna, PAYCO & Samsung Pay (South Korea).',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: 'Zero processing fees. Direct monthly or one-time sponsorships linked to your GitHub profile.',
            b2b_title: 'Corporate & B2B Invoicing (Foxy Laboratories OÜ)'
        },
        zh: {
            tag: '可持续开源项目',
            title: '支持 Freerouting 持续开发',
            subtitle: '帮助 Freerouting 保持免费、独立，并持续为全球 PCB 工程师改进自动布线性能。',
            lang_label: '语言：',
            tab_monthly: '按月赞助',
            tab_onetime: '单次捐赠',
            regional_hint_prefix: '想使用支付宝、TWINT、iDEAL 或 BLIK 支付？',
            regional_hint_action: '切换到单次捐赠',
            badge_recommended: '推荐',
            badge_popular: '最受欢迎',

            tier_supporter_title: '支持者',
            tier_supporter_desc: '覆盖云端 API 托管费用，维持自动化构建与测试流水线运行。',
            tier_supporter_cta: '每月赞助 $5',

            tier_hwpro_title: '硬件专业版赞助者',
            tier_hwpro_desc: '资助 AI 辅助 Bug 修复、DRC 精度校验与每周布线引擎改进。',
            tier_hwpro_cta: '每月赞助 $15',

            tier_patron_title: '项目赞助人',
            tier_patron_desc: '资助新布线功能研发、复杂 PR 审查以及 1,100+ 块电路板回归基准测试。',
            tier_patron_cta: '每月赞助 $50',

            tier_silver_title: '银牌赞助商',
            tier_silver_desc: '优先处理 Issue 和 Pull Request、直接联系维护者，并提供正式欧盟增值税发票。',
            tier_silver_cta: '每月赞助 $200',

            tier_gold_title: '金牌赞助商',
            tier_gold_desc: '专属优先 Issue 与 PR 支持、直接联系维护者，并提供正式欧盟增值税发票。',
            tier_gold_cta: '每月赞助 $500',

            tier_custom_monthly_title: '自定义金额',
            tier_custom_monthly_desc: '通过 GitHub Sponsors 选择任意按月赞助金额（零手续费）。',
            tier_custom_monthly_cta: '按月赞助',

            tier_coffee_title: '请喝一杯咖啡',
            tier_coffee_desc: '覆盖一天的云端 API 托管和自动化 CI 测试成本。',
            tier_coffee_cta: '捐赠 $10',

            tier_enthusiast_title: '电路板爱好者',
            tier_enthusiast_desc: '资助一次 AI 辅助的 Bug 排查与修复。',
            tier_enthusiast_cta: '捐赠 $25',

            tier_power_title: '高级布线支持者',
            tier_power_desc: '资助一次布线引擎优化与完整基准测试运行。',
            tier_power_cta: '捐赠 $50',

            tier_champion_title: '开源先锋',
            tier_champion_desc: '资助一次核心功能冲刺或复杂的 DRC 架构重构。',
            tier_champion_cta: '捐赠 $100',

            tier_benefactor_title: '杰出赞助者',
            tier_benefactor_desc: '覆盖一整周的开发工具、算力与项目维护支出。',
            tier_benefactor_cta: '捐赠 $250',

            tier_custom_onetime_title: '自定义金额',
            tier_custom_onetime_desc: '通过 Stripe 选择任意单次捐赠金额（支持银行卡、Apple Pay、Google Pay、支付宝及本地支付方式）。',
            tier_custom_onetime_cta: '单次捐赠',

            story_heading: '为什么您的支持至关重要',
            story_p1: '如果您使用过 Freerouting，一定体会过自动布线引擎高效完成复杂 PCB 走线、为您节省数小时手动布线时间的畅快感。',
            story_p2: '如今，Freerouting 为全球数万名硬件工程师、创客和学生提供支持，每月完成超过 100,000 次自动布线任务。',
            story_p3: '维持如此规模的开源项目稳定运行，需要持续的维护时间、云端 API 服务器托管，以及覆盖 1,100+ 块 PCB 基准测试集的持续验证。',
            story_p4: '项目最主要的直接现金支出用于多家供应商的 AI 编程模型费用——它们让我作为独立维护者能够更快地解决棘手的几何布线 Bug、审查 PR 并发布更新。我持续对比各模型性价比，让您的每一美元都最大化回馈到软件本身。',
            story_p5: '如果 Freerouting 曾为您节省时间或助力硬件项目落地，欢迎考虑按月赞助或单次捐赠。哪怕小小的每月支持，也能带来持久的推动力。',
            story_signoff: '感谢您一路同行，共同守护独立自由的开源硬件工具！',
            story_role: '（核心开发者与维护者）',

            channels_heading: '支持的支付方式与全球渠道',
            ch_cards_title: '全球信用卡与借记卡',
            ch_cards_desc: '支持全球 Visa、Mastercard、American Express、Discover、Diners Club、JCB 及银联（UnionPay）。',
            ch_wallets_title: '数字钱包（一键支付）',
            ch_wallets_desc: '在支持的设备上通过 Apple Pay、Google Pay 和 Stripe Link 快速安全结账。',
            ch_alipay_title: '支付宝（Alipay）',
            ch_alipay_desc: '中国用户可在所有单次 Stripe 捐赠档位中直接使用支付宝支付。',
            ch_regional_title: '欧洲及地区本地支付方式',
            ch_regional_desc: '支持 TWINT（瑞士）、Revolut Pay、SEPA、iDEAL & Wero、BLIK、Bancontact、EPS、MobilePay、Klarna、PAYCO 及 Samsung Pay。',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: '零平台手续费，直接关联您的 GitHub 账号进行按月或单次赞助。',
            b2b_title: '企业赞助与 B2B 发票（Foxy Laboratories OÜ）'
        },
        de: {
            tag: 'Nachhaltige Open Source',
            title: 'Freerouting-Entwicklung unterstützen',
            subtitle: 'Helfen Sie mit, Freerouting kostenlos, unabhängig und für PCB-Designer weltweit stetig besser zu halten.',
            lang_label: 'Sprache:',
            tab_monthly: 'Monatliches Sponsoring',
            tab_onetime: 'Einmalige Spende',
            regional_hint_prefix: 'Möchten Sie per TWINT, Alipay, iDEAL oder BLIK zahlen?',
            regional_hint_action: 'Zu Einmalige Spende wechseln',
            badge_recommended: 'Empfohlen',
            badge_popular: 'Am beliebtesten',

            tier_supporter_title: 'Unterstützer',
            tier_supporter_desc: 'Deckt Cloud-API-Hosting und hält automatisierte Builds sowie Test-Pipelines am Laufen.',
            tier_supporter_cta: '5 $/Monat sponsern',

            tier_hwpro_title: 'Hardware Pro',
            tier_hwpro_desc: 'Finanziert KI-gestützte Bugfixes, DRC-Genauigkeitsprüfungen und wöchentliche Verbesserungen der Routing-Engine.',
            tier_hwpro_cta: '15 $/Monat sponsern',

            tier_patron_title: 'Projekt-Förderer',
            tier_patron_desc: 'Finanziert neue Routing-Funktionen, komplexe PR-Reviews und 1.100-Board-Regressions-Benchmarks.',
            tier_patron_cta: '50 $/Monat sponsern',

            tier_silver_title: 'Silber-Sponsor',
            tier_silver_desc: 'Priorisierte Issue- und PR-Bearbeitung, direkter Maintainer-Kontakt und offizielle EU-USt-Rechnung.',
            tier_silver_cta: '200 $/Monat sponsern',

            tier_gold_title: 'Gold-Sponsor',
            tier_gold_desc: 'Dedizierter priorisierter Issue- und PR-Support, direkter Maintainer-Kontakt und offizielle EU-USt-Rechnung.',
            tier_gold_cta: '500 $/Monat sponsern',

            tier_custom_monthly_title: 'Eigener Betrag',
            tier_custom_monthly_desc: 'Wählen Sie einen eigenen monatlichen Betrag über GitHub Sponsors (ohne Gebühren).',
            tier_custom_monthly_cta: 'Sponsern',

            tier_coffee_title: 'Kaffee-Spender',
            tier_coffee_desc: 'Deckt einen Tag Cloud-API-Hosting und automatisierte CI-Prüfungen.',
            tier_coffee_cta: '10 $ spenden',

            tier_enthusiast_title: 'Platinen-Enthusiast',
            tier_enthusiast_desc: 'Finanziert eine KI-gestützte Fehleranalyse und -behebung.',
            tier_enthusiast_cta: '25 $ spenden',

            tier_power_title: 'Power Router',
            tier_power_desc: 'Finanziert eine Optimierungsrunde der Routing-Engine inklusive Benchmark-Lauf.',
            tier_power_cta: '50 $ spenden',

            tier_champion_title: 'Open-Source-Champion',
            tier_champion_desc: 'Finanziert einen gezielten Feature-Sprint oder ein komplexes DRC-Refactoring.',
            tier_champion_cta: '100 $ spenden',

            tier_benefactor_title: 'Förderer',
            tier_benefactor_desc: 'Deckt eine volle Woche Entwicklungstools, Rechenleistung und Wartung.',
            tier_benefactor_cta: '250 $ spenden',

            tier_custom_onetime_title: 'Eigener Betrag',
            tier_custom_onetime_desc: 'Wählen Sie einen beliebigen Einmalbetrag über Stripe (Karten, Apple Pay, Google Pay, TWINT oder regionale Methoden).',
            tier_custom_onetime_cta: 'Spenden',

            story_heading: 'Warum Ihre Unterstützung wichtig ist',
            story_p1: 'Wenn Sie Freerouting schon einmal genutzt haben, kennen Sie das gute Gefühl, wenn die Routing-Engine das komplexe Leiterbahn-Puzzle löst und Ihnen Stunden manueller Arbeit erspart.',
            story_p2: 'Heute unterstützt Freerouting zehntausende Hardware-Ingenieure, Maker und Studierende weltweit mit weit über 100.000 automatisierten Routing-Läufen pro Monat.',
            story_p3: 'Ein Projekt dieser Größe zuverlässig zu pflegen erfordert kontinuierliche Entwicklungszeit, aktives API-Server-Hosting und laufende Tests auf über 1.100 PCB-Benchmarks.',
            story_p4: 'Der größte Teil der direkten Projektkosten fließt in KI-Entwicklungsmodelle verschiedener Anbieter, die es einem einzelnen Maintainer ermöglichen, schwierige Geometrie-Bugs zu lösen, PRs zu prüfen und Updates viel schneller auszuliefern.',
            story_p5: 'Wenn Freerouting Ihnen Zeit gespart oder Ihre Hardware-Projekte vorangebracht hat, erwägen Sie bitte ein monatliches Sponsoring oder eine einmalige Spende. Schon ein kleiner monatlicher Beitrag bewirkt viel.',
            story_signoff: 'Vielen Dank, dass Sie Teil dieser Reise sind und freie Open-Source-Hardware-Tools unabhängig halten!',
            story_role: '(Hauptentwickler & Maintainer)',

            channels_heading: 'Unterstützte Zahlungsmethoden & Kanäle',
            ch_cards_title: 'Kredit- & Debitkarten (Weltweit)',
            ch_cards_desc: 'Unterstützt Visa, Mastercard, American Express, Discover, Diners Club, JCB und UnionPay weltweit.',
            ch_wallets_title: 'Digitale Wallets (1-Klick-Checkout)',
            ch_wallets_desc: 'Schneller und sicherer Checkout mit Apple Pay, Google Pay und Stripe Link auf allen unterstützten Geräten.',
            ch_alipay_title: 'Alipay (China)',
            ch_alipay_desc: 'Spender in China können bei allen einmaligen Stripe-Stufen direkt per Alipay zahlen.',
            ch_regional_title: 'Europäische & regionale Zahlungsmethoden',
            ch_regional_desc: 'TWINT (Schweiz), Revolut Pay, SEPA-Lastschrift, iDEAL & Wero, BLIK, Bancontact, EPS, MobilePay, Klarna, PAYCO & Samsung Pay.',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: 'Keine Zahlungsgebühren. Direktes monatliches oder einmaliges Sponsoring über Ihr GitHub-Profil.',
            b2b_title: 'Unternehmens- & B2B-Rechnungen (Foxy Laboratories OÜ)'
        },
        es: {
            tag: 'Código Abierto Sostenible',
            title: 'Apoya el Desarrollo de Freerouting',
            subtitle: 'Ayuda a mantener Freerouting gratuito, independiente y en mejora constante para diseñadores de PCB en todo el mundo.',
            lang_label: 'Idioma:',
            tab_monthly: 'Patrocinio Mensual',
            tab_onetime: 'Donación Única',
            regional_hint_prefix: '¿Pagas con Alipay, TWINT, iDEAL o BLIK?',
            regional_hint_action: 'Cambiar a Donación Única',
            badge_recommended: 'Recomendado',
            badge_popular: 'Más popular',

            tier_supporter_title: 'Colaborador',
            tier_supporter_desc: 'Cubre el alojamiento de la API en la nube y mantiene activas las compilaciones y pruebas automáticas.',
            tier_supporter_cta: 'Patrocinar $5/mes',

            tier_hwpro_title: 'Hardware Pro',
            tier_hwpro_desc: 'Financia correcciones de errores asistidas por IA, verificaciones de DRC y mejoras semanales del motor de enrutamiento.',
            tier_hwpro_cta: 'Patrocinar $15/mes',

            tier_patron_title: 'Mecenas del Proyecto',
            tier_patron_desc: 'Financia nuevas funciones de enrutamiento, revisiones complejas de PR y benchmarks de regresión en 1.100 placas.',
            tier_patron_cta: 'Patrocinar $50/mes',

            tier_silver_title: 'Patrocinador Plata',
            tier_silver_desc: 'Prioridad en incidencias y pull requests, contacto directo con el mantenedor y factura oficial con IVA de la UE.',
            tier_silver_cta: 'Patrocinar $200/mes',

            tier_gold_title: 'Patrocinador Oro',
            tier_gold_desc: 'Soporte prioritario dedicado para incidencias y PR, contacto directo con el mantenedor y factura oficial con IVA de la UE.',
            tier_gold_cta: 'Patrocinar $500/mes',

            tier_custom_monthly_title: 'Importe Personalizado',
            tier_custom_monthly_desc: 'Elige tu propio patrocinio mensual recurrente mediante GitHub Sponsors (sin comisiones).',
            tier_custom_monthly_cta: 'Patrocinar',

            tier_coffee_title: 'Café de Apoyo',
            tier_coffee_desc: 'Cubre un día de alojamiento de la API en la nube y pruebas automáticas de CI.',
            tier_coffee_cta: 'Donar $10',

            tier_enthusiast_title: 'Entusiasta de PCB',
            tier_enthusiast_desc: 'Financia la investigación y corrección asistida por IA de un error.',
            tier_enthusiast_cta: 'Donar $25',

            tier_power_title: 'Power Router',
            tier_power_desc: 'Financia una optimización del motor de enrutamiento y una ejecución completa de benchmarks.',
            tier_power_cta: 'Donar $50',

            tier_champion_title: 'Campeón Open Source',
            tier_champion_desc: 'Financia un sprint de funciones o una refactorización compleja de DRC.',
            tier_champion_cta: 'Donar $100',

            tier_benefactor_title: 'Benefactor',
            tier_benefactor_desc: 'Cubre una semana completa de herramientas de desarrollo, cómputo y mantenimiento.',
            tier_benefactor_cta: 'Donar $250',

            tier_custom_onetime_title: 'Importe Personalizado',
            tier_custom_onetime_desc: 'Elige cualquier donación única mediante Stripe (tarjetas, Apple Pay, Google Pay, Alipay o métodos regionales).',
            tier_custom_onetime_cta: 'Donar',

            story_heading: 'Por qué importa tu apoyo',
            story_p1: 'Si alguna vez has usado Freerouting, sabes lo satisfactorio que es ver al motor resolver el trazado de tus pistas PCB y ahorrarte horas de trabajo manual.',
            story_p2: 'Hoy Freerouting impulsa a decenas de miles de ingenieros de hardware, makers y estudiantes en todo el mundo, ejecutando más de 100.000 sesiones de enrutamiento al mes.',
            story_p3: 'Mantener un proyecto de esta escala requiere horas de mantenimiento, alojamiento continuo de la API y pruebas constantes sobre más de 1.100 diseños PCB de referencia.',
            story_p4: 'La mayor parte de los gastos directos del proyecto se destina a modelos de IA de desarrollo, que permiten a un único mantenedor resolver errores geométricos complejos, revisar PRs y lanzar mejoras mucho más rápido.',
            story_p5: 'Si Freerouting te ha ahorrado tiempo o ayudado a llevar tus placas a producción, considera un patrocinio mensual o una donación única. Incluso un pequeño aporte mensual marca una gran diferencia.',
            story_signoff: '¡Gracias por formar parte de este viaje y mantener independiente el software libre de diseño electrónico!',
            story_role: '(Desarrollador Principal y Mantenedor)',

            channels_heading: 'Métodos de Pago y Canales Globales',
            ch_cards_title: 'Tarjetas de Crédito y Débito (Global)',
            ch_cards_desc: 'Admite Visa, Mastercard, American Express, Discover, Diners Club, JCB y UnionPay en todo el mundo.',
            ch_wallets_title: 'Carteras Digitales (Pago en 1 Clic)',
            ch_wallets_desc: 'Pago rápido y seguro con Apple Pay, Google Pay y Stripe Link en dispositivos compatibles.',
            ch_alipay_title: 'Alipay (China)',
            ch_alipay_desc: 'Los donantes en China pueden contribuir directamente con Alipay en todos los niveles únicos de Stripe.',
            ch_regional_title: 'Métodos de Pago Europeos y Regionales',
            ch_regional_desc: 'TWINT (Suiza), Revolut Pay, domiciliación SEPA, iDEAL & Wero, BLIK, Bancontact, EPS, MobilePay, Klarna, PAYCO y Samsung Pay.',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: 'Cero comisiones. Patrocinios mensuales o únicos vinculados directamente a tu perfil de GitHub.',
            b2b_title: 'Facturación Corporativa y B2B (Foxy Laboratories OÜ)'
        },
        ja: {
            tag: '持続可能なオープンソース',
            title: 'Freerouting の開発を支援する',
            subtitle: '世界中の PCB 設計者のために、Freerouting を無料・独立したオープンソースとして改善し続けるためのご支援をお願いします。',
            lang_label: '言語:',
            tab_monthly: '月額スポンサー',
            tab_onetime: '単発の寄付',
            regional_hint_prefix: 'Alipay・TWINT・iDEAL・BLIK をご利用ですか？',
            regional_hint_action: '単発の寄付へ切り替える',
            badge_recommended: 'おすすめ',
            badge_popular: '一番人気',

            tier_supporter_title: 'サポーター',
            tier_supporter_desc: 'クラウド API ホスティングと自動ビルド・テストパイプラインの維持費を支えます。',
            tier_supporter_cta: '月額 $5 で支援',

            tier_hwpro_title: 'ハードウェアプロ',
            tier_hwpro_desc: 'AI 支援によるバグ修正、DRC 精度検証、毎週の配線エンジン改善を支えます。',
            tier_hwpro_cta: '月額 $15 で支援',

            tier_patron_title: 'プロジェクトパトロン',
            tier_patron_desc: '新しい配線機能の開発、複雑な PR レビュー、1,100 基板の回帰ベンチマークを支えます。',
            tier_patron_cta: '月額 $50 で支援',

            tier_silver_title: 'シルバースポンサー',
            tier_silver_desc: 'Issue・PR の優先トリアージ、メンテナーへの直接連絡、正式な EU VAT 請求書発行に対応します。',
            tier_silver_cta: '月額 $200 で支援',

            tier_gold_title: 'ゴールドスポンサー',
            tier_gold_desc: '専任の優先 Issue・PR サポート、メンテナーへの直接連絡、正式な EU VAT 請求書発行に対応します。',
            tier_gold_cta: '月額 $500 で支援',

            tier_custom_monthly_title: 'カスタム金額',
            tier_custom_monthly_desc: 'GitHub Sponsors で任意の月額スポンサー金額を選べます（決済手数料無料）。',
            tier_custom_monthly_cta: 'スポンサーになる',

            tier_coffee_title: 'コーヒー1杯分の支援',
            tier_coffee_desc: '1日分のクラウド API ホスティングと自動 CI チェックを支えます。',
            tier_coffee_cta: '$10 を寄付',

            tier_enthusiast_title: '基板エンスージアスト',
            tier_enthusiast_desc: 'AI 支援によるバグ調査と修正 1 件を支えます。',
            tier_enthusiast_cta: '$25 を寄付',

            tier_power_title: 'パワールーター',
            tier_power_desc: '配線エンジンの最適化とフルベンチマーク実行を支えます。',
            tier_power_cta: '$50 を寄付',

            tier_champion_title: 'オープンソースチャンピオン',
            tier_champion_desc: '集中機能開発スプリントまたは複雑な DRC リファクタリングを支えます。',
            tier_champion_cta: '$100 を寄付',

            tier_benefactor_title: 'ベネファクター',
            tier_benefactor_desc: '1週間分の開発ツール、計算資源、メンテナンス費用をカバーします。',
            tier_benefactor_cta: '$250 を寄付',

            tier_custom_onetime_title: 'カスタム金額',
            tier_custom_onetime_desc: 'Stripe で任意の単発金額を寄付できます（カード、Apple Pay、Google Pay、Alipay、地域決済に対応）。',
            tier_custom_onetime_cta: '寄付する',

            story_heading: 'ご支援が重要な理由',
            story_p1: 'Freerouting を使ったことがあれば、自動配線エンジンが複雑な PCB パターンを鮮やかに解決し、何時間もの手作業を節約してくれる心地よさをご存じだと思います。',
            story_p2: '現在 Freerouting は世界中の数万人のハードウェア技術者・メイカー・学生に利用され、毎月 10 万回以上の自動配線セッションを実行しています。',
            story_p3: 'この規模のプロジェクトを安定運用し続けるには、継続的な保守時間、API サーバー運用費、そして 1,100 基板以上のベンチマーク検証が欠かせません。',
            story_p4: 'プロジェクトの直接的な現金支出の大半は複数プロバイダーの AI 開発モデル費用です。これにより個人メンテナーでも難解な幾何バグの修正や PR レビュー、改善リリースを大幅に高速化できています。',
            story_p5: 'Freerouting があなたの作業時間を短縮したりハードウェア開発の助けになったりしたなら、月額スポンサーまたは単発のご寄付をご検討ください。少額の継続支援でも大きな力になります。',
            story_signoff: 'オープンソースのハードウェア設計ツールを独立して守り続ける旅にご参加いただき、心から感謝いたします！',
            story_role: '（リード開発者・メンテナー）',

            channels_heading: '対応決済方法とグローバルチャネル',
            ch_cards_title: 'クレジットカード・デビットカード（世界対応）',
            ch_cards_desc: 'Visa、Mastercard、American Express、Discover、Diners Club、JCB、UnionPay に対応しています。',
            ch_wallets_title: 'デジタルウォレット（ワンクリック決済）',
            ch_wallets_desc: '対応デバイスで Apple Pay、Google Pay、Stripe Link を使って素早く安全に決済できます。',
            ch_alipay_title: 'Alipay（中国）',
            ch_alipay_desc: '中国からのご支援は、すべての単発 Stripe プランで Alipay を直接ご利用いただけます。',
            ch_regional_title: '欧州・地域決済手段',
            ch_regional_desc: 'TWINT（スイス）、Revolut Pay、SEPA、iDEAL & Wero、BLIK、Bancontact、EPS、MobilePay、Klarna、PAYCO、Samsung Pay に対応。',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: '手数料無料。GitHub アカウントに紐づけた月額・単発スポンサーシップに対応しています。',
            b2b_title: '法人・B2B 請求書発行（Foxy Laboratories OÜ）'
        },
        fr: {
            tag: 'Open Source Durable',
            title: 'Soutenir le Développement de Freerouting',
            subtitle: 'Aidez à garder Freerouting gratuit, indépendant et en amélioration continue pour les concepteurs de PCB du monde entier.',
            lang_label: 'Langue :',
            tab_monthly: 'Parrainage Mensuel',
            tab_onetime: 'Don Ponctuel',
            regional_hint_prefix: 'Vous payez via Alipay, TWINT, iDEAL ou BLIK ?',
            regional_hint_action: 'Passer au Don Ponctuel',
            badge_recommended: 'Recommandé',
            badge_popular: 'Le plus populaire',

            tier_supporter_title: 'Supporter',
            tier_supporter_desc: 'Couvre l\'hébergement de l\'API cloud et maintient les builds et tests automatisés en fonctionnement.',
            tier_supporter_cta: 'Parrainer 5 $/mois',

            tier_hwpro_title: 'Hardware Pro',
            tier_hwpro_desc: 'Finance les corrections de bugs assistées par IA, les vérifications DRC et les améliorations hebdomadaires du routeur.',
            tier_hwpro_cta: 'Parrainer 15 $/mois',

            tier_patron_title: 'Mécène du Projet',
            tier_patron_desc: 'Finance de nouvelles fonctions de routage, des revues de PR complexes et les benchmarks sur 1 100 cartes.',
            tier_patron_cta: 'Parrainer 50 $/mois',

            tier_silver_title: 'Sponsor Argent',
            tier_silver_desc: 'Tri prioritaire des tickets et pull requests, contact direct avec le mainteneur et facture officielle TVA UE.',
            tier_silver_cta: 'Parrainer 200 $/mois',

            tier_gold_title: 'Sponsor Or',
            tier_gold_desc: 'Support prioritaire dédié sur vos tickets et PR, contact direct avec le mainteneur et facture officielle TVA UE.',
            tier_gold_cta: 'Parrainer 500 $/mois',

            tier_custom_monthly_title: 'Montant Libre',
            tier_custom_monthly_desc: 'Choisissez votre propre montant mensuel via GitHub Sponsors (zéro frais de traitement).',
            tier_custom_monthly_cta: 'Parrainer',

            tier_coffee_title: 'Pause Café',
            tier_coffee_desc: 'Couvre une journée d\'hébergement de l\'API cloud et de tests CI automatisés.',
            tier_coffee_cta: 'Donner 10 $',

            tier_enthusiast_title: 'Passionné de PCB',
            tier_enthusiast_desc: 'Finance l\'analyse et la correction assistée par IA d\'un bug.',
            tier_enthusiast_cta: 'Donner 25 $',

            tier_power_title: 'Power Router',
            tier_power_desc: 'Finance une passe d\'optimisation du moteur de routage et un benchmark complet.',
            tier_power_cta: 'Donner 50 $',

            tier_champion_title: 'Champion Open Source',
            tier_champion_desc: 'Finance un sprint de fonctionnalités ou une refonte DRC complexe.',
            tier_champion_cta: 'Donner 100 $',

            tier_benefactor_title: 'Bienfaiteur',
            tier_benefactor_desc: 'Couvre une semaine complète d\'outils de développement, de calcul et de maintenance.',
            tier_benefactor_cta: 'Donner 250 $',

            tier_custom_onetime_title: 'Montant Libre',
            tier_custom_onetime_desc: 'Choisissez n\'importe quel montant ponctuel via Stripe (cartes, Apple Pay, Google Pay, Alipay ou moyens régionaux).',
            tier_custom_onetime_cta: 'Donner',

            story_heading: 'Pourquoi votre soutien compte',
            story_p1: 'Si vous avez déjà utilisé Freerouting, vous savez combien il est satisfaisant de voir le moteur résoudre le routage de vos pistes PCB et vous faire gagner des heures de travail manuel.',
            story_p2: 'Aujourd\'hui, Freerouting accompagne des dizaines de milliers d\'ingénieurs électroniciens, makers et étudiants dans le monde, avec bien plus de 100 000 sessions de routage par mois.',
            story_p3: 'Maintenir un projet de cette ampleur demande un travail régulier, l\'hébergement continu de l\'API et des validations permanentes sur plus de 1 100 cartes PCB de référence.',
            story_p4: 'La majeure partie des dépenses directes du projet finance les modèles d\'IA de développement, permettant à un mainteneur indépendant de corriger des bugs géométriques complexes, relire les PR et livrer des améliorations beaucoup plus vite.',
            story_p5: 'Si Freerouting vous a fait gagner du temps ou aidé à concrétiser vos cartes, envisagez un parrainage mensuel ou un don ponctuel. Même une petite contribution mensuelle fait une vraie différence.',
            story_signoff: 'Merci de faire partie de cette aventure et de préserver l\'indépendance des outils open source pour l\'électronique !',
            story_role: '(Développeur Principal & Mainteneur)',

            channels_heading: 'Moyens de Paiement et Canaux Internationaux',
            ch_cards_title: 'Cartes Bancaires (International)',
            ch_cards_desc: 'Accepte Visa, Mastercard, American Express, Discover, Diners Club, JCB et UnionPay dans le monde entier.',
            ch_wallets_title: 'Portefeuilles Numériques (Paiement en 1 Clic)',
            ch_wallets_desc: 'Paiement rapide et sécurisé avec Apple Pay, Google Pay et Stripe Link sur tout appareil compatible.',
            ch_alipay_title: 'Alipay (Chine)',
            ch_alipay_desc: 'Les donateurs en Chine peuvent contribuer directement via Alipay sur tous les dons ponctuels Stripe.',
            ch_regional_title: 'Moyens de Paiement Européens & Régionaux',
            ch_regional_desc: 'TWINT (Suisse), Revolut Pay, prélèvement SEPA, iDEAL & Wero, BLIK, Bancontact, EPS, MobilePay, Klarna, PAYCO & Samsung Pay.',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: 'Aucun frais de traitement. Parrainage mensuel ou ponctuel lié directement à votre compte GitHub.',
            b2b_title: 'Facturation Entreprise & B2B (Foxy Laboratories OÜ)'
        },
        pt: {
            tag: 'Código Aberto Sustentável',
            title: 'Apoie o Desenvolvimento do Freerouting',
            subtitle: 'Ajude a manter o Freerouting gratuito, independente e em evolução constante para projetistas de PCB no mundo todo.',
            lang_label: 'Idioma:',
            tab_monthly: 'Patrocínio Mensal',
            tab_onetime: 'Doação Única',
            regional_hint_prefix: 'Vai pagar com Alipay, TWINT, iDEAL ou BLIK?',
            regional_hint_action: 'Mudar para Doação Única',
            badge_recommended: 'Recomendado',
            badge_popular: 'Mais popular',

            tier_supporter_title: 'Apoiador',
            tier_supporter_desc: 'Cobre a hospedagem da API na nuvem e mantém builds e testes automatizados em operação.',
            tier_supporter_cta: 'Patrocinar $5/mês',

            tier_hwpro_title: 'Hardware Pro',
            tier_hwpro_desc: 'Financia correções de bugs assistidas por IA, verificações de DRC e melhorias semanais no motor de roteamento.',
            tier_hwpro_cta: 'Patrocinar $15/mês',

            tier_patron_title: 'Patrono do Projeto',
            tier_patron_desc: 'Financia novos recursos de roteamento, revisões complexas de PR e benchmarks em 1.100 placas.',
            tier_patron_cta: 'Patrocinar $50/mês',

            tier_silver_title: 'Patrocinador Prata',
            tier_silver_desc: 'Triagem prioritária de issues e pull requests, contato direto com o mantenedor e fatura oficial com IVA da UE.',
            tier_silver_cta: 'Patrocinar $200/mês',

            tier_gold_title: 'Patrocinador Ouro',
            tier_gold_desc: 'Suporte prioritário dedicado para issues e PRs, contato direto com o mantenedor e fatura oficial com IVA da UE.',
            tier_gold_cta: 'Patrocinar $500/mês',

            tier_custom_monthly_title: 'Valor Personalizado',
            tier_custom_monthly_desc: 'Escolha o valor mensal recorrente via GitHub Sponsors (sem taxas de processamento).',
            tier_custom_monthly_cta: 'Patrocinar',

            tier_coffee_title: 'Café de Apoio',
            tier_coffee_desc: 'Cobre um dia de hospedagem da API na nuvem e verificações automáticas de CI.',
            tier_coffee_cta: 'Doar $10',

            tier_enthusiast_title: 'Entusiasta de PCB',
            tier_enthusiast_desc: 'Financia a investigação e correção assistida por IA de um bug.',
            tier_enthusiast_cta: 'Doar $25',

            tier_power_title: 'Power Router',
            tier_power_desc: 'Financia uma rodada de otimização do motor de roteamento e benchmark completo.',
            tier_power_cta: 'Doar $50',

            tier_champion_title: 'Campeão Open Source',
            tier_champion_desc: 'Financia um sprint focado de recursos ou uma refatoração complexa de DRC.',
            tier_champion_cta: 'Doar $100',

            tier_benefactor_title: 'Benfeitor',
            tier_benefactor_desc: 'Cobre uma semana inteira de ferramentas de desenvolvimento, computação e manutenção.',
            tier_benefactor_cta: 'Doar $250',

            tier_custom_onetime_title: 'Valor Personalizado',
            tier_custom_onetime_desc: 'Escolha qualquer valor único via Stripe (cartões, Apple Pay, Google Pay, Alipay ou métodos regionais).',
            tier_custom_onetime_cta: 'Doar',

            story_heading: 'Por que o seu apoio faz diferença',
            story_p1: 'Se você já usou o Freerouting, sabe como é gratificante ver o motor resolver o roteamento das trilhas da sua PCB e economizar horas de trabalho manual.',
            story_p2: 'Hoje o Freerouting atende dezenas de milhares de engenheiros de hardware, makers e estudantes no mundo todo, executando mais de 100.000 sessões de roteamento por mês.',
            story_p3: 'Manter um projeto dessa escala confiável exige horas dedicadas de manutenção, hospedagem contínua da API e validação constante em mais de 1.100 benchmarks de PCB.',
            story_p4: 'A maior parte das despesas diretas do projeto vai para modelos de IA de desenvolvimento, que permitem a um único mantenedor corrigir bugs geométricos complexos, revisar PRs e entregar melhorias muito mais rápido.',
            story_p5: 'Se o Freerouting economizou seu tempo ou ajudou a tirar seus projetos de hardware do papel, considere um patrocínio mensal ou uma doação única. Mesmo um pequeno apoio mensal faz diferença duradoura.',
            story_signoff: 'Obrigado por fazer parte desta jornada e por manter independentes as ferramentas open source de hardware!',
            story_role: '(Desenvolvedor Principal e Mantenedor)',

            channels_heading: 'Métodos de Pagamento e Canais Globais',
            ch_cards_title: 'Cartões de Crédito e Débito (Global)',
            ch_cards_desc: 'Aceita Visa, Mastercard, American Express, Discover, Diners Club, JCB e UnionPay no mundo inteiro.',
            ch_wallets_title: 'Carteiras Digitais (Checkout em 1 Clique)',
            ch_wallets_desc: 'Checkout rápido e seguro com Apple Pay, Google Pay e Stripe Link em qualquer dispositivo compatível.',
            ch_alipay_title: 'Alipay (China)',
            ch_alipay_desc: 'Doadores na China podem contribuir diretamente via Alipay em todas as opções de doação única da Stripe.',
            ch_regional_title: 'Métodos de Pagamento Europeus e Regionais',
            ch_regional_desc: 'TWINT (Suíça), Revolut Pay, débito SEPA, iDEAL & Wero, BLIK, Bancontact, EPS, MobilePay, Klarna, PAYCO e Samsung Pay.',
            ch_github_title: 'GitHub Sponsors',
            ch_github_desc: 'Zero taxas de processamento. Patrocínios mensais ou únicos ligados diretamente ao seu perfil GitHub.',
            b2b_title: 'Faturamento Corporativo e B2B (Foxy Laboratories OÜ)'
        }
    };

    function normalizeLang(raw) {
        if (!raw || typeof raw !== 'string') {
            return 'en';
        }
        var base = raw.toLowerCase().trim().split(/[-_]/)[0];
        return TRANSLATIONS[base] ? base : 'en';
    }

    function detectInitialLanguage() {
        try {
            var params = new URLSearchParams(window.location.search);
            var paramLang = params.get('lang');
            if (paramLang) {
                return normalizeLang(paramLang);
            }
        } catch (e) {}

        var navLang = (navigator.languages && navigator.languages.length > 0)
            ? navigator.languages[0]
            : navigator.language;
        return normalizeLang(navLang);
    }

    function applyDonateLanguage(langCode, userInitiated) {
        var resolved = normalizeLang(langCode);
        var dict = TRANSLATIONS[resolved] || TRANSLATIONS.en;

        document.documentElement.lang = resolved;

        document.querySelectorAll('[data-i18n]').forEach(function(el) {
            var key = el.getAttribute('data-i18n');
            if (key && Object.prototype.hasOwnProperty.call(dict, key)) {
                el.textContent = dict[key];
            }
        });

        var select = document.getElementById('donate-lang-select');
        if (select && select.value !== resolved) {
            select.value = resolved;
        }

        if (userInitiated && window.FRWebTelemetry && typeof window.FRWebTelemetry.track === 'function') {
            window.FRWebTelemetry.track('language_changed', {
                selected_language: resolved
            });
        }
    }

    window.applyDonateLanguage = applyDonateLanguage;

    document.addEventListener('DOMContentLoaded', function() {
        var initialLang = detectInitialLanguage();
        applyDonateLanguage(initialLang, false);

        var select = document.getElementById('donate-lang-select');
        if (select) {
            select.addEventListener('change', function() {
                applyDonateLanguage(select.value, true);
            });
        }
    });
})();
