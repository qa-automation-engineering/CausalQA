pipeline {
    agent any
    options { disableConcurrentBuilds(); timeout(time: 20, unit: 'MINUTES') }
    stages {
        stage('Verify implemented scope') {
            steps { sh 'python3 scripts/regression.py --out "verification-runs/jenkins-${BUILD_NUMBER}"' }
        }
    }
    post {
        always {
            junit allowEmptyResults: false, testResults: 'verification-runs/jenkins-*/run-*/junit.xml'
            archiveArtifacts artifacts: 'verification-runs/jenkins-*/**', allowEmptyArchive: false
        }
    }
}
