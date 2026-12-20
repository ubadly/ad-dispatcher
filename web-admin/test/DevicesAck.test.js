import { describe, expect, it, vi } from 'vitest'

vi.mock('../src/utils/http', () => ({
  default: { get: vi.fn(), post: vi.fn() }
}))

import http from '../src/utils/http'
import { pollAckUntilDone } from '../src/views/DevicesAck'

describe('pollAckUntilDone', () => {
  it('returns completed ack after polling twice', async () => {
    vi.useFakeTimers()
    http.get
      .mockResolvedValueOnce({ data: { done: false, ok: false, error: '' } })
      .mockResolvedValueOnce({ data: { done: true, ok: true, error: '' } })

    const promise = pollAckUntilDone('m1', 3000, 250)
    await vi.advanceTimersByTimeAsync(250)
    await vi.advanceTimersByTimeAsync(250)
    const result = await promise

    expect(result).toEqual({ done: true, ok: true, error: '' })
    expect(http.get).toHaveBeenCalledTimes(2)
    expect(http.get).toHaveBeenLastCalledWith('/api/admin/commands/m1/ack')
    vi.useRealTimers()
  })

  it('returns timeout when ack never completes', async () => {
    vi.useFakeTimers()
    http.get.mockResolvedValue({ data: { done: false, ok: false, error: '' } })
    const promise = pollAckUntilDone('m2', 500, 250)
    await vi.advanceTimersByTimeAsync(750)
    const result = await promise
    expect(result).toEqual({ done: false, ok: false, error: '' })
    vi.useRealTimers()
  })
})
