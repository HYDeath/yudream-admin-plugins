import { describe, expect, it } from 'vitest'
import { agentPreviewRequest, pathPatternError, sessionTitle } from './studio-plan'
import type { WorkspacePlan } from '../types'

describe('studio path and preview boundaries', () => {
  it('accepts different subpaths while rejecting full URLs, query rules and malformed placeholders', () => {
    for (const path of ['/news/{id}', '/docs/*', '/class/{id}.html', '/*', '/']) expect(pathPatternError(path)).toBe('')
    for (const path of ['', 'example.com/docs/*', 'https://example.com/docs/*', '/news?type=a', '/news#part', '/news/{}', '/news/{id', '/news/id}']) expect(pathPatternError(path)).not.toBe('')
  })

  it('keeps the exact path and selected template in an unsaved preview', () => {
    const plan = { site: { id: 'site', name: 'Example', hosts: ['example.com'], accessMode: 'PUBLIC_HTTP', responseType: 'HTML', redirectHosts: [] },
      rules: { detailUrlPattern: '/docs/*', detailType: 'HTML', fields: [] },
      template: { id: 'docs-template', name: 'Docs', mode: 'STRUCTURED', fixture: {} } } as unknown as WorkspacePlan
    const request = agentPreviewRequest(plan, 'https://example.com/docs/start')
    expect(request.siteId).toBe('site')
    expect(request.rules?.detailUrlPattern).toBe('/docs/*')
    expect(request.version.templateId).toBe('docs-template')
    expect(request.version.parseRules?.siteId).toBe('site')
    expect(request.site).not.toHaveProperty('secretRef')
  })

  it('uses saved session names and falls back to the first requirement for older sessions', () => {
    const session = { siteId: '', templateId: '', agentCode: '', messages: [{ role: 'user', content: '为 /docs/* 设计卡片' }], createdAt: 0, updatedAt: 0 }
    expect(sessionTitle(session)).toBe('为 /docs/* 设计卡片')
    expect(sessionTitle({ ...session, title: '文档卡片' })).toBe('文档卡片')
  })
})
