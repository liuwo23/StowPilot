// 在 Node.js 中调用 jlink 打包后的 3dbinpacking（目标机无需安装 Java）。
//
// 用法:
//   node examples/node/pack.mjs <输入目录> <结果csv>
//
// 作为模块:
//   import { pack } from './examples/node/pack.mjs';
//   const { code, stdout, stderr } = await pack('./case01', './result.csv');
//
// 退出码: 0 = 已产出方案（可能含移出）；1 = 输入/读写错误；2 = 一件都放不下。

import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');

function defaultDist() {
    const os = { darwin: 'macos', linux: 'linux', win32: 'windows' }[process.platform];
    const arch = { arm64: 'arm64', x64: 'x64' }[process.arch];
    if (!os || !arch) {
        throw new Error(`不支持的平台: ${process.platform}/${process.arch}`);
    }
    return path.join(ROOT, 'dist', `3dbinpacking-${os}-${arch}`);
}

/**
 * 调用打包后的 CLI。
 *
 * @param {string} inputDir  包含 Container.csv 与 CargoOrder.csv 的目录
 * @param {string} outputFile 结果 CSV 路径
 * @returns {Promise<{code:number, stdout:string, stderr:string, outputFile:string}>}
 */
export function pack(inputDir, outputFile) {
    return new Promise((resolve, reject) => {
        const dist = process.env.BP_DIST || defaultDist();
        const java = path.join(dist, 'runtime', 'bin',
            process.platform === 'win32' ? 'java.exe' : 'java');
        const jar = path.join(dist, 'lib', '3dbinpacking.jar');

        if (!existsSync(java) || !existsSync(jar)) {
            reject(new Error(`找不到打包产物 ${dist}，请先运行 scripts/build-dist.sh`));
            return;
        }

        const child = spawn(java, ['-jar', jar, '--input', inputDir, '--output', outputFile], {
            stdio: ['ignore', 'pipe', 'pipe'],
        });

        let stdout = '';
        let stderr = '';
        child.stdout.setEncoding('utf8');
        child.stderr.setEncoding('utf8');
        child.stdout.on('data', (chunk) => { stdout += chunk; });
        child.stderr.on('data', (chunk) => { stderr += chunk; });

        child.on('error', reject);
        child.on('close', (code) => {
            resolve({ code: code ?? 1, stdout, stderr, outputFile });
        });
    });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
    const [inputDir, outputFile] = process.argv.slice(2);
    if (!inputDir || !outputFile) {
        console.error('用法: node examples/node/pack.mjs <输入目录> <结果csv>');
        process.exit(1);
    }

    try {
        const result = await pack(inputDir, outputFile);
        process.stdout.write(result.stdout);
        process.stderr.write(result.stderr);
        process.exit(result.code);
    } catch (error) {
        console.error(`调用失败: ${error.message}`);
        process.exit(1);
    }
}
