import { defineConfig } from 'vitepress'

const base = '/mmupnp-kt/'
const api = { text: 'API リファレンス', link: '/api/', target: '_self' }

export default defineConfig({
    lang: 'ja-JP',
    title: 'mmupnp-kt',
    description: 'mmupnp-kt は JVM と Android で UPnP 機器の探索・操作とデバイスの公開ができる Kotlin ライブラリです。',
    base,
    head: [['link', { rel: 'icon', type: 'image/svg+xml', href: base + 'icon.svg' }]],
    outDir: '../build/site',
    srcExclude: ['design/**', 'spec/**', 'guide/design-policy.md', 'guide/code-style.md'],
    themeConfig: {
        logo: '/icon.svg',
        nav: [
            { text: '利用ガイド', link: '/guide/usage' },
            api,
        ],
        sidebar: [
            { text: 'はじめに', link: '/' },
            { text: '利用ガイド', link: '/guide/usage' },
            { text: '対応範囲', link: '/support' },
            { text: '旧版からの移行', link: '/guide/migration-from-mmupnp' },
            api,
        ],
        socialLinks: [{ icon: 'github', link: 'https://github.com/ohmae/mmupnp-kt' }],
        search: { provider: 'local' },
        outline: { label: 'このページの内容', level: [2, 3] },
        sidebarMenuLabel: 'メニュー',
        returnToTopLabel: 'ページ上部へ',
        docFooter: { prev: '前へ', next: '次へ' },
    },
})
