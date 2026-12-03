FROM harbor.nbhooya.net/base-image/openjdk:21
WORKDIR /app
COPY ./target/*.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["sh","-c","java -jar $JAVA_OPTS /app/app.jar $PARAMS"]
