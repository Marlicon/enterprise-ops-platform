import { copyFileSync, existsSync, mkdirSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const source = resolve(root, 'dist')
const target = resolve(
  root,
  '..',
  'platform-app',
  'src',
  'main',
  'resources',
  'static',
)

if (!existsSync(source)) {
  console.error('未找到 frontend/dist，请先执行 npm run build')
  process.exit(1)
}

function copyDir(from, to) {
  mkdirSync(to, { recursive: true })
  for (const entry of readdirSync(from)) {
    const sourcePath = resolve(from, entry)
    const targetPath = resolve(to, entry)
    if (statSync(sourcePath).isDirectory()) {
      copyDir(sourcePath, targetPath)
    } else {
      copyFileSync(sourcePath, targetPath)
    }
  }
}

rmSync(target, { recursive: true, force: true })
copyDir(source, target)
writeFileSync(resolve(target, '.gitkeep'), '')
console.log(`已同步 ${source} -> ${target}`)
