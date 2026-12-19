import { defineConfig } from 'vitepress'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const require = createRequire(import.meta.url)

// List of archived doc versions (e.g. ["1.0.0"]), built by CI from git tags.
// The dev server and the "latest" build always serve the working-tree docs.
const versions: string[] = JSON.parse(
  readFileSync(fileURLToPath(new URL('../versions.json', import.meta.url)), 'utf-8'),
)

// When CI builds an archived version, it sets DOCS_VERSION so links and the
// version switcher stay correct under the /JetWhale/<version>/ sub-path.
const docsVersion = process.env.DOCS_VERSION // undefined => latest
const base = docsVersion ? `/JetWhale/${docsVersion}/` : '/JetWhale/'

export default defineConfig({
  // The markdown content lives in the repo's plain docs/ directory;
  // all site tooling stays under website/.
  srcDir: '../docs',
  vite: {
    publicDir: fileURLToPath(new URL('../public', import.meta.url)),
    resolve: {
      alias: {
        // The markdown sources in ../docs sit outside this npm project, so
        // bare imports injected into them (by the SSR transform) don't find
        // website/node_modules on their own — pin them explicitly. They must
        // point at the ESM builds: require.resolve('vue') returns the CJS
        // entry, which bundles a second Vue runtime and breaks hydration
        // (search, nav menu, and appearance toggle all stop responding).
        'vue/server-renderer': fileURLToPath(
          new URL('../node_modules/vue/server-renderer/index.mjs', import.meta.url),
        ),
        vue: fileURLToPath(
          new URL('../node_modules/vue/dist/vue.runtime.esm-bundler.js', import.meta.url),
        ),
      },
    },
  },
  title: 'JetWhale',
  description:
    'A next-generation, extensible debugging tool for Kotlin and Compose apps',
  base,
  lastUpdated: true,
  head: [
    ['link', { rel: 'icon', type: 'image/svg+xml', href: `${base}icon.svg` }],
    ['link', { rel: 'icon', type: 'image/png', href: `${base}icon.png` }],
  ],
  ignoreDeadLinks: [/^https?:\/\/localhost/],
  markdown: {
    image: { lazyLoading: true },
  },
  themeConfig: {
    logo: '/icon.svg',
    nav: [
      { text: 'Guide', link: '/guide/what-is-jetwhale' },
      {
        text: 'Plugins',
        link: '/guide/network-inspector',
        activeMatch: '^/guide/(network-inspector|compose-semantics-inspector|nav3-navigator|debug-actions|custom-views|storage-inspector|coroutine-inspector|device-mirror)',
      },
      { text: 'Plugin Development', link: '/guide/developing-plugins' },
      { text: 'Reference', link: '/reference/protocol', activeMatch: '^/reference/' },
      {
        text: docsVersion ?? 'latest',
        items: [
          { text: 'latest', link: 'https://kitakkun.github.io/JetWhale/' },
          ...versions.map((v) => ({
            text: v,
            link: `https://kitakkun.github.io/JetWhale/${v}/`,
          })),
        ],
      },
    ],
    sidebar: [
      {
        text: 'Introduction',
        items: [
          { text: 'What is JetWhale?', link: '/guide/what-is-jetwhale' },
          { text: 'Getting Started', link: '/guide/getting-started' },
        ],
      },
      {
        text: 'Connecting Apps',
        items: [
          { text: 'Connecting Devices', link: '/guide/connecting' },
          { text: 'ADB Auto Port Mapping', link: '/guide/adb-auto-port-mapping' },
          { text: 'Configuring the Agent', link: '/guide/agent-configuration' },
        ],
      },
      {
        text: 'The Host',
        items: [
          { text: 'The Host Window', link: '/guide/host-window' },
          { text: 'Host Settings', link: '/guide/host-settings' },
          { text: 'MCP Server', link: '/guide/mcp-server' },
        ],
      },
      {
        text: 'Official Plugins',
        items: [
          { text: 'Network Inspector', link: '/guide/network-inspector' },
          { text: 'Compose Semantics Inspector', link: '/guide/compose-semantics-inspector' },
          { text: 'Nav3 Navigator', link: '/guide/nav3-navigator' },
          { text: 'Debug Actions', link: '/guide/debug-actions' },
          { text: 'Custom Views', link: '/guide/custom-views' },
          { text: 'Storage Inspector', link: '/guide/storage-inspector' },
          { text: 'Coroutine Inspector', link: '/guide/coroutine-inspector' },
          { text: 'Device Mirror', link: '/guide/device-mirror' },
        ],
      },
      {
        text: 'Plugin Development',
        items: [
          { text: 'Developing Plugins', link: '/guide/developing-plugins' },
          { text: 'QA Agent', link: '/guide/qa-agent' },
        ],
      },
      {
        text: 'Reference',
        items: [
          { text: 'Protocol', link: '/reference/protocol' },
          { text: 'Artifacts & Compatibility', link: '/reference/artifacts' },
          { text: 'Built-in MCP Tools', link: '/reference/mcp-tools' },
          { text: 'Semantics Tree', link: '/reference/semantics-tree' },
        ],
      },
    ],
    socialLinks: [
      { icon: 'github', link: 'https://github.com/kitakkun/JetWhale' },
    ],
    search: { provider: 'local' },
    footer: {
      message: 'Released under the Apache License 2.0.',
      copyright: 'Copyright © kitakkun',
    },
  },
})
