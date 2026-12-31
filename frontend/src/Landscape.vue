<template>
  <svg viewBox="0 0 800 1000" preserveAspectRatio="xMidYMid slice" aria-hidden="true" class="landscape">
    <defs>
      <linearGradient id="sky" x2="0" y2="1">
        <stop stop-color="#2856cc" />
        <stop offset=".3" stop-color="#578fee" />
        <stop offset=".51" stop-color="#9dceff" />
        <stop offset=".68" stop-color="#ffdfb1" />
      </linearGradient>
      <linearGradient id="water" x2="0" y2="1">
        <stop stop-color="#acd8ff" />
        <stop offset=".4" stop-color="#5a9ee5" />
        <stop offset="1" stop-color="#2852b6" />
      </linearGradient>
      <linearGradient id="ridge" x2=".1" y2="1">
        <stop stop-color="#5986de" />
        <stop offset="1" stop-color="#315abf" />
      </linearGradient>
      <linearGradient id="base" x2="0" y2="1">
        <stop stop-color="#142f7e" stop-opacity="0" />
        <stop offset="1" stop-color="#10235f" stop-opacity=".85" />
      </linearGradient>
      <linearGradient id="sun" x2="0" y2="1">
        <stop stop-color="#fffced" />
        <stop offset="1" stop-color="#ffe5b0" />
      </linearGradient>
      <g id="tree">
        <path
          d="M0 0l-6 22 3-1-10 20 6-2-11 20 8-3-14 23 20-4v16h7V75l20 5-14-24 9 4L6 38l6 2-9-19 3 1z"
        />
      </g>
      <path id="cloud" d="M0 28l54-4Q70 7 94 15Q124-14 160 14Q183 9 191 22L255 28z" />
    </defs>
    <path fill="url(#sky)" d="M0 0h800v1000H0z" />
    <g fill="white" opacity=".72">
      <circle
        v-for="i in 32"
        :key="i"
        :cx="(i * 137) % 800"
        :cy="(i * i * 23) % 328"
        :r="i % 4 === 1 ? 1.5 : 0.8"
      />
      <path
        v-for="(p, i) in ['213 196', '616 118', '672 298', '129 320']"
        :key="p"
        :transform="'translate(' + p + ') scale(' + (i % 2 ? 1 : 0.63) + ')'"
        d="M0-10Q1 0 7 0Q1 0 0 10Q-1 0-7 0Q-1 0 0-10"
      />
    </g>
    <circle cx="517" cy="477" r="150" fill="#ffe2bd" opacity=".12" />
    <circle cx="517" cy="477" r="113" fill="#fff2cb" opacity=".16" />
    <circle cx="517" cy="477" r="88" fill="url(#sun)" />
    <g fill="#fff4df" opacity=".7">
      <use href="#cloud" transform="translate(-24 405) scale(1.35 1.1)" />
      <use href="#cloud" transform="translate(604 366)" />
      <use href="#cloud" transform="translate(330 476) scale(.82 .5)" />
      <use href="#cloud" transform="translate(503 502) scale(1.3 .69)" />
    </g>
    <path d="M0 587l97-51 67 13 126-68 68 43 24-6 86 58 66-35 53 6 90-45 140 41v170H0z" fill="#95b8ef" />
    <path
      d="M0 529l97-70 53 46 24-7 48 34 40-9 149 107 110-42 20 7 124-130 35 32 30-17 70 28v219H0z"
      fill="#779fe7"
    />
    <path
      fill="#e2edff"
      d="M525 610l140-145 35 32 30-17 70 28v24l-60-25-6 13-35-12-18 13-20-31-16 38-10-10-9 27-8-3z"
    />
    <path d="M0 500l90 38 111-121 35 39 24 9 31 45 30 11 91 84 109 61H0z" fill="url(#ridge)" />
    <path d="M0 565l90-27 111-121-15 49 17 4-38 52-12-1-47 72-7-12-57 36z" fill="#95baf3" />
    <path fill="#f6f7ff" d="M93 536l108-119 35 39 24 9 31 45-46-28 4 16-43-31-12 35-8-21-28 18 11-22z" />
    <path d="M800 489l-78 80-35-2-28 24-45 8-111 55-140 21h437z" fill="#517dd8" />
    <path d="M0 655h800v345H0z" fill="url(#water)" />
    <path d="M0 558l173 34 35 22 191 41-174 23-225-4z" fill="#3c68cb" />
    <path d="M800 551l-83 32-32 29-80 17-34 19-114 25 147 11h196z" fill="#325dc0" />
    <g fill="#ffe4b0" opacity=".8">
      <path
        v-for="i in 19"
        :key="i"
        :transform="'translate(' + (505 + ((i * 17) % 43)) + ' ' + (667 + i * 6) + ')'"
        :d="'M-23 0l' + (28 + ((i * 97) % 49)) + ' 1 -25 2z'"
      />
    </g>
    <path
      v-for="i in 64"
      :key="i"
      :transform="'translate(' + ((i * 73) % 800) + ' ' + (674 + ((i * i) % 167)) + ')'"
      :d="'M0 0h' + (12 + (i % 9) * 6)"
      stroke="#cce7ff"
      stroke-width="1.6"
      opacity=".5"
    />
    <g transform="translate(435 706)">
      <path d="M0 0l-35 49H0z" fill="#fff9e8" />
      <path d="M4 14l17 35H4z" fill="#ffd397" />
      <path d="M-37 52h63l-10 8h-45z" fill="#193e8f" />
      <path d="M-26 63h48l-22 4 16 4h-36z" fill="#c7e7fd" />
    </g>
    <path d="M0 608Q107 632 194 698l75 24-269 37z" fill="#20459f" />
    <path d="M800 650Q672 665 619 716l-71 23 252 34z" fill="#254cae" />
    <g fill="#264fab">
      <use
        v-for="i in 50"
        :key="i"
        href="#tree"
        :transform="
          'translate(' +
          i * 5 +
          ' ' +
          (600 + i * 2.2 - ((i * i) % 29)) +
          ') scale(' +
          (0.35 + (i % 4) * 0.09) +
          ')'
        "
      />
    </g>
    <path d="M0 745Q159 722 296 811T800 768v232H0z" fill="#22449b" />
    <g fill="#173784">
      <use
        v-for="i in 23"
        :key="i"
        href="#tree"
        :transform="
          'translate(' +
          (537 + i * 12) +
          ' ' +
          (814 - i * 6 - ((i * i) % 45)) +
          ') scale(' +
          (0.58 + (i % 6) * 0.14) +
          ')'
        "
      />
      <path d="M0 789Q185 862 399 863T800 733v267H0z" />
    </g>
    <g fill="#102967">
      <use
        v-for="i in 12"
        :key="i"
        href="#tree"
        :transform="
          'translate(' +
          (i * 19 - 38) +
          ' ' +
          (634 + i * 15 - ((i * i) % 61)) +
          ') scale(' +
          (1.6 + (i % 4) * 0.4) +
          ')'
        "
      />
    </g>
    <path d="M0 694h800v306H0z" fill="url(#base)" />
    <path
      d="M-15 362C161 383 372 372 337 281C302 200 174 312 305 336C398 352 494 293 528 230"
      stroke="#fff"
      stroke-dasharray="7 9"
      stroke-width="2.1"
      opacity=".87"
      fill="none"
    />
    <g transform="translate(481 214) rotate(-13)">
      <path d="M0 0l156-34L55 25z" fill="#fff" />
      <path d="M55 25l5 41 96-100z" fill="#9dc0ff" />
      <path d="M60 66l21-29-15-6z" fill="#5778d2" />
      <path d="M66 31l49 29 41-94z" fill="#eef6ff" />
    </g>
  </svg>
</template>
