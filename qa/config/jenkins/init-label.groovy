// init-label.groovy — Jenkins 启动时把内置节点打上夜间回归标签
// Jenkinsfile.nightly 的 agent label 为 fleexspace-nightly；本机装配
// 与独立小机单机装配均以内置节点执行（夜间全量禁止并发，单执行器
// 即可）。迁独立小机后若改专用 agent 节点，在该节点上打同名标签、
// 本脚本可移除。由 jenkins-local.sh setup 拷入 JENKINS_HOME/init.groovy.d/。
import jenkins.model.Jenkins

def j = Jenkins.get()
j.setLabelString('fleexspace-nightly')
j.setNumExecutors(1)
j.save()
println '[fleexspace] built-in node label=fleexspace-nightly executors=1'
