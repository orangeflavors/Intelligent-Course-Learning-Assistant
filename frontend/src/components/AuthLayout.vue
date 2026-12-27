<script setup lang="ts">
import { MessagesSquare, Quote, Search, ShieldCheck, Sparkles } from 'lucide-vue-next'

defineProps<{ mode: 'login' | 'register' }>()
</script>

<template>
  <div class="auth-page">
    <section class="auth-art" aria-hidden="true">
      <div class="art-grid"></div>
      <div class="art-orb orb-one"></div>
      <div class="art-orb orb-two"></div>
      <div class="art-orb orb-three"></div>

      <RouterLink to="/login" class="auth-brand">
        <img src="/logo.svg" alt="" />
        <span>知课</span>
        <em>ICLA</em>
      </RouterLink>

      <div class="art-copy">
        <span class="art-eyebrow"><Sparkles /> Intelligent Course Learning Assistant</span>
        <h1>让每一次提问，<br /><span>都能回到课程原文。</span></h1>
        <p>面向课程学习的智能回答与知识检索系统。基于已发布的课程资料，给出带引用的回答，让结论有据可查。</p>
      </div>

      <div class="art-visual">
        <img src="/assistant.svg" alt="" class="art-bot" />
        <div class="art-card">
          <div class="art-card-head">
            <span class="art-avatar"><img src="/logo.svg" alt="" /></span>
            <div>
              <b>知课 · 有据回答</b>
              <small>已通过引用核验</small>
            </div>
            <span class="art-verified"><ShieldCheck /> 已核验</span>
          </div>
          <div class="art-q">TCP 为什么需要三次握手？</div>
          <div class="art-a">
            三次握手让双方确认各自的初始序列号，并验证两个方向都能收发。<button tabindex="-1">1</button>
            <span class="art-quote"><Quote /> 引用原文：传输层与连接管理 · 第 3 页</span>
          </div>
        </div>
      </div>

      <div class="art-features">
        <div><Search /><span><b>混合检索</b>关键词 + 语义双路定位</span></div>
        <div><MessagesSquare /><span><b>有据问答</b>逐条核验每个引用</span></div>
        <div><ShieldCheck /><span><b>课程边界</b>范围固定，权限即时生效</span></div>
      </div>

      <div class="art-foot">ICLA · 首期 P0 学习闭环　/　检索 · 问答 · 核对 · 回看</div>
    </section>

    <section class="auth-panel">
      <div class="auth-mobile-brand">
        <img src="/logo.svg" alt="" />
        <span>知课</span>
        <em>ICLA</em>
      </div>
      <div class="auth-box">
        <slot />
      </div>
      <div class="auth-panel-foot">
        <span>回答由 AI 依据课程资料生成，请核对引用原文。</span>
        <span>·</span>
        <span>不构成教师正式答复或成绩认定</span>
      </div>
    </section>
  </div>
</template>

<style scoped lang="scss">
.auth-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(440px, 47%) minmax(0, 1fr);
  background: var(--surface);
}

.auth-art {
  position: relative;
  overflow: hidden;
  background: linear-gradient(154deg, #1b1838 0%, #28205b 42%, #3d2f9e 78%, #5645d8 100%);
  color: #fff;
  padding: 42px 48px 32px;
  display: flex;
  flex-direction: column;
  min-height: 100vh;
}
.art-grid {
  position: absolute;
  inset: 0;
  background-image: linear-gradient(rgba(255, 255, 255, 0.035) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.035) 1px, transparent 1px);
  background-size: 46px 46px;
  mask-image: radial-gradient(ellipse 90% 72% at 50% 34%, #000 28%, transparent 78%);
  pointer-events: none;
}
.art-orb {
  position: absolute;
  border-radius: 50%;
  filter: blur(4px);
  pointer-events: none;
}
.orb-one {
  width: 480px;
  height: 480px;
  right: -150px;
  top: -170px;
  background: radial-gradient(circle at 40% 40%, rgba(154, 138, 255, 0.55), rgba(113, 90, 255, 0) 68%);
}
.orb-two {
  width: 420px;
  height: 420px;
  left: -160px;
  bottom: -140px;
  background: radial-gradient(circle at 55% 40%, rgba(95, 170, 255, 0.26), rgba(95, 170, 255, 0) 68%);
}
.orb-three {
  width: 260px;
  height: 260px;
  right: 10%;
  bottom: 24%;
  background: radial-gradient(circle, rgba(255, 177, 232, 0.16), transparent 68%);
}

.auth-brand {
  position: relative;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  color: #fff;
  font-size: 23px;
  font-weight: 760;
  letter-spacing: 0.5px;
  width: fit-content;
  img { width: 36px; height: 36px; filter: drop-shadow(0 6px 14px rgba(0, 0, 0, 0.25)); }
  em {
    font-style: normal;
    font-size: 10.5px;
    letter-spacing: 0.11em;
    font-weight: 700;
    padding: 2px 6px;
    border-radius: 6px;
    background: rgba(255, 255, 255, 0.12);
    border: 1px solid rgba(255, 255, 255, 0.16);
    color: #dcd7ff;
    margin-left: 1px;
  }
  &:hover { color: #fff; }
}

.art-copy {
  position: relative;
  z-index: 2;
  margin-top: clamp(40px, 7.5vh, 84px);
  max-width: 520px;
  .art-eyebrow {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-size: 10.5px;
    font-weight: 650;
    letter-spacing: 0.13em;
    text-transform: uppercase;
    color: #c5bfff;
    background: rgba(255, 255, 255, 0.075);
    border: 1px solid rgba(255, 255, 255, 0.1);
    border-radius: 999px;
    padding: 5px 10px;
    margin-bottom: 20px;
    svg { width: 12px; height: 12px; }
  }
  h1 {
    color: #fff;
    font-size: clamp(34px, 3.6vw, 48px);
    line-height: 1.32;
    letter-spacing: -0.02em;
    font-weight: 720;
    text-wrap: balance;
    span {
      background: linear-gradient(100deg, #d6ceff 0%, #b7a9ff 45%, #f4d8ff 100%);
      -webkit-background-clip: text;
      background-clip: text;
      color: transparent;
    }
  }
  p {
    margin-top: 18px;
    color: #bdb9df;
    font-size: 14px;
    line-height: 1.85;
    max-width: 430px;
  }
}

.art-visual {
  position: relative;
  z-index: 2;
  margin-top: clamp(24px, 4vh, 42px);
  max-width: 470px;
}
.art-bot {
  width: 188px;
  margin-left: auto;
  margin-bottom: -18px;
  margin-right: 8px;
  filter: drop-shadow(0 22px 28px rgba(9, 6, 41, 0.38));
  animation: art-float 5.6s ease-in-out infinite;
}
@keyframes art-float {
  0%, 100% { transform: translateY(0); }
  50% { transform: translateY(-7px); }
}
.art-card {
  border-radius: 19px;
  padding: 16px 17px 15px;
  background: rgba(255, 255, 255, 0.095);
  border: 1px solid rgba(255, 255, 255, 0.14);
  backdrop-filter: blur(18px);
  box-shadow: 0 24px 54px rgba(8, 5, 38, 0.32);
}
.art-card-head {
  display: flex;
  align-items: center;
  gap: 9px;
  .art-avatar {
    width: 28px;
    height: 28px;
    border-radius: 9px;
    background: rgba(255, 255, 255, 0.12);
    display: grid;
    place-items: center;
    img { width: 22px; height: 22px; }
  }
  b { display: block; font-size: 12px; color: #fff; font-weight: 620; line-height: 1.4; }
  small { display: block; font-size: 10px; color: #b0abd8; margin-top: 1px; }
  .art-verified {
    margin-left: auto;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 10px;
    color: #b6efd9;
    background: rgba(70, 210, 165, 0.12);
    border: 1px solid rgba(127, 227, 196, 0.18);
    padding: 3px 7px;
    border-radius: 999px;
    svg { width: 11px; height: 11px; }
  }
}
.art-q {
  margin-top: 13px;
  margin-left: 36px;
  width: fit-content;
  max-width: 86%;
  background: rgba(255, 255, 255, 0.11);
  border-radius: 11px 11px 3px 11px;
  padding: 7px 11px;
  font-size: 12px;
  color: #f1efff;
}
.art-a {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.8;
  color: #dedbf4;
  button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 16px;
    height: 16px;
    margin: 0 3px;
    border-radius: 5px;
    background: rgba(177, 165, 255, 0.28);
    color: #fff;
    font-size: 9px;
    font-weight: 700;
    vertical-align: 1px;
    cursor: default;
  }
  .art-quote {
    display: flex;
    align-items: center;
    gap: 5px;
    margin-top: 8px;
    font-size: 10px;
    color: #a8a5cb;
    svg { width: 11px; height: 11px; }
  }
}

.art-features {
  position: relative;
  z-index: 2;
  display: flex;
  flex-wrap: wrap;
  gap: 10px 22px;
  margin-top: auto;
  padding-top: 26px;
  > div {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 11.5px;
    color: #c5c2e3;
    svg { width: 16px; height: 16px; color: #a99eff; flex-shrink: 0; }
    b { color: #eceaff; font-weight: 600; display: block; font-size: 12px; line-height: 1.4; }
    span { line-height: 1.45; }
  }
}
.art-foot {
  position: relative;
  z-index: 2;
  margin-top: 22px;
  padding-top: 14px;
  border-top: 1px solid rgba(255, 255, 255, 0.09);
  color: #8582ad;
  font-size: 10px;
  letter-spacing: 0.04em;
}

.auth-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 42px 34px 26px;
  background:
    radial-gradient(ellipse 52% 40% at 86% 4%, #f1efff 0, rgba(248, 247, 255, 0) 72%),
    #fff;
  min-height: 100vh;
}
.auth-box {
  width: min(100%, 402px);
  margin: auto 0;
}
.auth-mobile-brand {
  display: none;
  align-items: center;
  gap: 8px;
  font-size: 21px;
  font-weight: 750;
  color: var(--ink-strong);
  img { width: 33px; height: 33px; }
  em { font-style: normal; font-size: 10px; color: var(--accent); background: var(--accent-soft); padding: 2px 5px; border-radius: 5px; letter-spacing: 0.08em; }
}
.auth-panel-foot {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
  color: #a3a8ba;
  font-size: 10.5px;
  line-height: 1.6;
  text-align: center;
  margin-top: 28px;
}

@media (max-width: 1020px) {
  .auth-page { grid-template-columns: 41% minmax(0, 1fr); }
  .auth-art { padding: 34px 30px 26px; }
  .art-bot { width: 150px; }
  .art-features { gap: 8px 14px; }
  .art-features > div:nth-child(3) { display: none; }
}

@media (max-width: 860px) {
  .auth-page { display: block; background: #fbfbfe; }
  .auth-art { display: none; }
  .auth-panel {
    min-height: 100dvh;
    justify-content: flex-start;
    padding: 26px 22px 22px;
    background: radial-gradient(ellipse 88% 42% at 50% 0%, #efedff 0, #fbfbfe 74%);
  }
  .auth-mobile-brand { display: flex; margin-bottom: 32px; align-self: flex-start; }
  .auth-box { margin: 0 auto; }
  .auth-panel-foot { margin-top: auto; padding-top: 28px; }
}
</style>
