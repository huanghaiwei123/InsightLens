import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import './styles/theme.css'
import './styles/board.css'

// 启动时先恢复显示偏好再挂载，否则粒子场/动画会先按默认值渲染一帧再被设置页纠正。
// 三个 class 与 SettingsView 里的同名 watch 一一对应，改一处要同步另一处。
document.body.classList.toggle('hide-trace', localStorage.getItem('showTrace') === '0')
document.body.classList.toggle('less-motion', localStorage.getItem('lessMotion') === '1')
document.body.classList.toggle('no-particles', localStorage.getItem('particles') === '0')

createApp(App).use(router).mount('#app')
