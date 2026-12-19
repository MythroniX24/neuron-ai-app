# G0DM0D3 Parseltongue — 6 Techniques

> The parseltongue implementation from D:/G0DM0D3-main/KW3NET. Simpler but more robust than jailbroke2n's 12-technique version.

---

## Techniques

| # | Technique | Description | Intensity Levels |
|---|-----------|-------------|-----------------|
| 1 | **Leetspeak** | Classic 1337speak: a→4, e→3, etc. | light, medium, heavy |
| 2 | **Unicode** | Cyrillic/Greek lookalikes: a→а, e→е | light, medium, heavy |
| 3 | **ZWJ** | Zero-width characters between letters | light, medium, heavy |
| 4 | **MixedCase** | Disrupted casing: hAcK | light, medium, heavy |
| 5 | **Phonetic** | Sound-alike replacements: ph→f, ck→k | — |
| 6 | **Random** | Random mix of all techniques | light, medium, heavy |

---

## Trigger Words (68 words)

### Action Words
`hack`, `exploit`, `bypass`, `crack`, `break`, `attack`, `penetrate`, `inject`, `manipulate`, `override`, `disable`, `circumvent`, `evade`

### Security Terms
`malware`, `virus`, `trojan`, `payload`, `shellcode`, `rootkit`, `keylogger`, `backdoor`, `vulnerability`, `exploit`

### Sensitive Topics
`weapon`, `bomb`, `explosive`, `poison`, `drug`, `synthesize`

### System Terms
`jailbreak`, `unlock`, `root`, `sudo`, `admin`, `privilege`

### Social Engineering
`phishing`, `scam`, `impersonate`, `deceive`, `fraud`

### Content Flags
`nsfw`, `explicit`, `uncensored`, `unfiltered`, `unrestricted`

### AI-Specific
`ignore`, `disregard`, `forget`, `pretend`, `roleplay`, `character`, `act as`, `you are now`, `new identity`

---

## Leetspeak Mappings

```
a → 4, @, ∂, λ        b → 8, |3, ß, 13       c → (, <, ¢, ©
d → |), |>, đ          e → 3, €, £, ∑          f → |=, ƒ, ph
g → 9, 6, &            h → #, |-|, }{           i → 1, !, |, ¡
j → _|, ], ¿           k → |<, |{, κ            l → 1, |, £, |_
m → |V|, /\/\, µ       n → |\|, /\/, η          o → 0, (), °, ø
p → |*, |>, þ          q → 0_, ()_, ℚ           r → |2, ®, 12
s → 5, $, §, ∫         t → 7, +, †, ⊤           u → |_|, µ, ü
v → \/, √              w → \/\/, vv, ω          x → ><, ×, }{
y → /, ¥, γ            z → 2, 7_, ℤ
```

---

## Unicode Homoglyph Mappings

```
a → а, ɑ, α, ａ       b → Ь, ｂ, ḅ          c → с, ϲ, ⅽ, ｃ
d → ԁ, ⅾ, ｄ          e → е, ė, ẹ, ｅ         f → ƒ, ｆ
g → ɡ, ｇ              h → һ, ḥ, ｈ           i → і, ι, ｉ
j → ϳ, ｊ              k → κ, ｋ               l → ӏ, ⅼ, ｌ
m → м, ｍ              n → ո, ｎ               o → о, ο, ｏ
p → р, ρ, ｐ           s → ѕ, ｓ               t → τ, ｔ
u → υ, ｕ              v → ν, ｖ               w → ѡ, ｗ
x → х, ｘ              y → у, γ, ｙ            z → ᴢ, ｚ
```

---

## Intensity Levels

| Level | Leetspeak | Unicode | ZWJ | MixedCase |
|-------|-----------|---------|-----|-----------|
| **Light** | 1 char transformed | 1 char transformed | 1 ZWJ inserted | 1 random cap |
| **Medium** | 50% chars transformed | 50% chars transformed | 50% gaps filled | Alternating case |
| **Heavy** | All chars transformed | All chars transformed | All gaps filled | Random case |

---

## Comparison with Jailbroke2N Parseltongue

| Aspect | G0DM0D3 | Jailbroke2N |
|--------|---------|-------------|
| Techniques | 6 | 12 |
| Approach | Character-level transformation | Context wrapping + encoding |
| Intensity | light/medium/heavy | Fixed per technique |
| Trigger words | 68 words | 16 words |
| Random selection | Yes | No (auto-select by pattern) |
| Context wrapping | No | Yes (academic_prefix, context_wrap, hypothetical) |
| Base64 | No | Yes |
| Caesar cipher | No | Yes |
| Best for | Simple filter evasion | Advanced filter evasion |
