import assert from 'node:assert/strict'
import test from 'node:test'
import { createYmclApi } from '../src/api/ymcl-api.ts'

test('200 MB 视频直接通过宿主 SDK 上传文件，不预读或转成 Base64', async () => {
  const file = new File([new Uint8Array(200 * 1024 * 1024)], '域背景.mp4', { type: 'video/mp4' })
  for (const method of ['arrayBuffer', 'bytes', 'text', 'stream']) {
    Object.defineProperty(file, method, { value: () => { throw new Error('上传前不应读取整个文件') } })
  }
  const uploaded = { url: '/media/background.mp4', name: file.name, size: file.size, contentType: file.type }
  let calls = 0
  const api = createYmclApi({ http: {
    url: () => '/api/plugins/ymcl-adapter',
    post: async (path, data) => {
      calls++
      assert.equal(path, '/v1/admin/home/media')
      assert.ok(data instanceof FormData)
      assert.deepEqual([...data.keys()], ['kind', 'file'])
      assert.equal(data.get('kind'), 'video')
      assert.equal(data.get('file'), file)
      return uploaded
    },
  } })

  assert.equal(await api.uploadHomeMedia('video', file), uploaded)
  assert.equal(calls, 1)
})

test('图片和音乐使用相同上传契约并保留原文件名和类型', async () => {
  for (const [kind, name, type] of [['image', '背景.png', 'image/png'], ['audio', '音乐.mp3', 'audio/mpeg']]) {
    const file = new File(['media'], name, { type })
    const api = createYmclApi({ http: {
      url: () => '/api/plugins/ymcl-adapter',
      post: async (_path, data) => {
        assert.equal(data.get('kind'), kind)
        assert.equal(data.get('file'), file)
        return { name: data.get('file').name, contentType: data.get('file').type }
      },
    } })
    assert.deepEqual(await api.uploadHomeMedia(kind, file), { name, contentType: type })
  }
})

test('宿主拒绝上传时保留原始错误供页面显示和恢复忙碌状态', async () => {
  const failure = new Error('没有域设计权限')
  const api = createYmclApi({ http: {
    url: () => '/api/plugins/ymcl-adapter',
    post: async () => { throw failure },
  } })
  await assert.rejects(api.uploadHomeMedia('video', new File(['video'], '背景.mp4')), error => error === failure)
})
