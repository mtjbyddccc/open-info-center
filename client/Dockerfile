FROM harbor.nbhooya.net/public/nginx:1.26.3

# 将dist目录下的文件复制到容器中的/usr/share/nginx/html目录下
COPY dist/ /usr/share/nginx/html/

# 暴露80端口
EXPOSE 80

# 使用Nginx运行Vue应用
CMD ["nginx", "-g", "daemon off;"]
