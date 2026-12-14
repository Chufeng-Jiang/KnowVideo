import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  isSameVideo,
  isValidHttpUrl,
  normalizeHttpUrl,
  parseVideoUrl,
  videoKey,
  withTimestamp,
} from '../lib/urlParser.js'

test('recognizes Bilibili videos and preserves query parameters', () => {
  const parsed = parseVideoUrl('https://www.bilibili.com/video/BV1xx411c7mD?p=2&spm_id_from=333')
  assert.equal(parsed.ok, true)
  assert.equal(parsed.url, 'https://www.bilibili.com/video/BV1xx411c7mD?p=2&spm_id_from=333')
})

test('recognizes Bilibili mobile and short-link domains', () => {
  assert.equal(parseVideoUrl('https://m.bilibili.com/video/BV1xx411c7mD').ok, true)
  assert.equal(parseVideoUrl('https://b23.tv/ab12cd3').ok, true)
})

test('rejects non-video Bilibili pages', () => {
  assert.equal(parseVideoUrl('https://www.bilibili.com/').ok, false)
  assert.equal(parseVideoUrl('https://live.bilibili.com/12345').ok, false)
  assert.equal(parseVideoUrl('https://space.bilibili.com/946974').ok, false)
})

test('recognizes YouTube watch, Shorts, live, and embed pages', () => {
  assert.equal(parseVideoUrl('https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30s').ok, true)
  assert.equal(parseVideoUrl('https://www.youtube.com/shorts/dQw4w9WgXcQ').ok, true)
  assert.equal(parseVideoUrl('https://www.youtube.com/live/dQw4w9WgXcQ').ok, true)
  assert.equal(parseVideoUrl('https://www.youtube.com/embed/dQw4w9WgXcQ').ok, true)
})

test('recognizes youtu.be links', () => {
  const parsed = parseVideoUrl('https://youtu.be/dQw4w9WgXcQ?t=10')
  assert.equal(parsed.ok, true)
  assert.equal(parsed.url, 'https://youtu.be/dQw4w9WgXcQ?t=10')
})

test('rejects non-video YouTube pages and missing v parameters', () => {
  assert.equal(parseVideoUrl('https://www.youtube.com/').ok, false)
  assert.equal(parseVideoUrl('https://www.youtube.com/feed/subscriptions').ok, false)
  assert.equal(parseVideoUrl('https://www.youtube.com/watch?list=PL123').ok, false)
})

test('adds missing URL schemes', () => {
  const parsed = parseVideoUrl('bilibili.com/video/BV1xx411c7mD')
  assert.equal(parsed.ok, true)
  assert.equal(parsed.url, 'https://bilibili.com/video/BV1xx411c7mD')
})

test('rejects unparseable or non-video input', () => {
  assert.equal(parseVideoUrl('').ok, false)
  assert.equal(parseVideoUrl('   ').ok, false)
  assert.equal(parseVideoUrl('arbitrary text').ok, false)
  assert.equal(parseVideoUrl('https://vimeo.com/76979871').ok, false)
})

test('manual fallback validates only HTTP/HTTPS', () => {
  assert.equal(isValidHttpUrl('https://vimeo.com/76979871'), true)
  assert.equal(isValidHttpUrl('http://example.com/video.mp4'), true)
  assert.equal(isValidHttpUrl('ftp://example.com/video.mp4'), false)
  assert.equal(isValidHttpUrl('not a link'), false)
  assert.equal(isValidHttpUrl(''), false)
})

test('videoKey normalizes query variations', () => {
  assert.equal(
    videoKey('https://www.bilibili.com/video/BV1xx411c7mD?spm_id_from=333.1007'),
    videoKey('https://www.bilibili.com/video/BV1xx411c7mD?p=1'),
  )
  assert.equal(
    videoKey('https://www.youtube.com/watch?v=dQw4w9WgXcQ'),
    videoKey('https://youtu.be/dQw4w9WgXcQ'),
  )
})

test('Bilibili identity distinguishes parts and preserves the case-sensitive video ID', () => {
  const base = 'https://www.bilibili.com/video/BV1xx411c7mD'
  assert.equal(isSameVideo(base, `${base}?p=2`), false)
  assert.equal(isSameVideo(`${base}?p=2`, `${base}?p=2&t=30`), true)
  assert.equal(isSameVideo(base, base.replace('mD', 'md')), false)
  assert.equal(videoKey(`${base}?p=NaN`), null)
})

test('manual URLs are normalized before being submitted', () => {
  assert.equal(normalizeHttpUrl('  vimeo.com/76979871  '), 'https://vimeo.com/76979871')
  assert.equal(normalizeHttpUrl('ftp://example.com/video'), null)
  assert.equal(withTimestamp('https://youtu.be/abc', NaN), null)
  assert.equal(withTimestamp('https://youtu.be/abc', Infinity), null)
})

test('videoKey returns null for unresolved identities', () => {
  assert.equal(videoKey('https://b23.tv/ab12cd3'), null)
  assert.equal(videoKey('https://vimeo.com/76979871'), null)
  assert.equal(videoKey('not a link'), null)
})

test('isSameVideo returns false for uncertain identities', () => {
  assert.equal(isSameVideo('https://b23.tv/ab12cd3', 'https://b23.tv/ab12cd3'), false)
  assert.equal(
    isSameVideo(
      'https://www.bilibili.com/video/BV1xx411c7mD',
      'https://www.bilibili.com/video/BV2yy522d8nE',
    ),
    false,
  )
})

test('withTimestamp adds site-specific start parameters', () => {
  assert.equal(
    withTimestamp('https://www.bilibili.com/video/BV1xx411c7mD', 30),
    'https://www.bilibili.com/video/BV1xx411c7mD?t=30',
  )
  assert.equal(
    withTimestamp('https://www.youtube.com/watch?v=dQw4w9WgXcQ', 30),
    'https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30s',
  )
})

test('withTimestamp replaces existing t parameters', () => {
  assert.equal(
    withTimestamp('https://www.bilibili.com/video/BV1xx411c7mD?t=5&p=2', 90),
    'https://www.bilibili.com/video/BV1xx411c7mD?t=90&p=2',
  )
})

test('withTimestamp returns null on parsing failure', () => {
  assert.equal(withTimestamp('arbitrary text', 30), null)
})

test('invalid video identities cannot be prefilled', () => {
  for (const url of [
    'https://www.bilibili.com/video/',
    'https://www.bilibili.com/video/BVabc?p=0',
    'https://youtube.com/shorts/abc/foo',
  ]) {
    assert.equal(parseVideoUrl(url).ok, false)
    assert.equal(videoKey(url), null)
  }
})
